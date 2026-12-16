package nextflow.lakefs

import io.lakefs.clients.sdk.ApiClient
import io.lakefs.clients.sdk.BranchesApi
import io.lakefs.clients.sdk.ObjectsApi
import io.lakefs.clients.sdk.model.BranchCreation
import nextflow.Global
import nextflow.Session
import spock.lang.Requires
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Timeout

import java.nio.file.Files
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * Live check (needs a lakeFS server, same env as LakeFSNioSpec): two runs that share a branch and commit, each on
 * its own run branch (see LakeFSRunBranchSpec for the rules).
 */
@Timeout(300)
@Requires({
    System.getenv('LAKEFS_ACCESS_KEY')
            && System.getenv('LAKEFS_SECRET_KEY')
            && System.getenv('LAKEFS_API_URL')
            && System.getenv('LAKEFS_TEST_REPO')
            && System.getenv('LAKEFS_TEST_BRANCH')
})
class LakeFSRunBranchLiveSpec extends Specification implements LakeFSBaseSpec {

    static final String REPO = System.getenv('LAKEFS_TEST_REPO')

    @Shared ObjectsApi objectsApi
    @Shared BranchesApi branchesApi
    @Shared String base = 'tmp-runbranch-' + System.currentTimeMillis()
    @Shared List<String> sessions = (1..6).collect { UUID.randomUUID().toString() }

    ObjectsApi getLakeFSClient() { objectsApi }

    def setupSpec() {
        def apiClient = new ApiClient()
        apiClient.setBasePath(System.getenv('LAKEFS_API_URL'))
        apiClient.setUsername(System.getenv('LAKEFS_ACCESS_KEY'))
        apiClient.setPassword(System.getenv('LAKEFS_SECRET_KEY'))
        objectsApi = new ObjectsApi(apiClient)
        branchesApi = new BranchesApi(apiClient)
        branchesApi.createBranch(REPO, new BranchCreation().name(base).source(System.getenv('LAKEFS_TEST_BRANCH'))).execute()
    }

    def cleanupSpec() {
        final List<String> runBranches = []
        try {
            runBranches.addAll(branchesApi.listBranches(REPO).prefix('nf-').showHidden(true).amount(1000).execute().results*.id
                    .findAll { String id -> sessions.any { id.startsWith("nf-${it}-${base}-".toString()) } })
        }
        catch (Throwable ignored) { }
        ([base] + runBranches).each {
            try { branchesApi.deleteBranch(REPO, it).force(true).execute() } catch (Throwable ignored) { }
        }
    }

    private NextflowLakeFSFileSystemProvider provider() {
        def config = [lakefs: [accessKey: System.getenv('LAKEFS_ACCESS_KEY'), secretKey: System.getenv('LAKEFS_SECRET_KEY'),
                               apiUrl: System.getenv('LAKEFS_API_URL'), transferMode: System.getenv('LAKEFS_TRANSFER_MODE') ?: 'signed_url']]
        Global.config = config
        Global.session = Mock(Session) { getConfig() >> config }
        return (NextflowLakeFSFileSystemProvider) lakeFSpath("lakefs://${REPO}/${base}/x").fileSystem.provider()
    }

    /** What a run has: its own file system for the shared branch (each Nextflow run is its own process). */
    private NextflowLakeFSFileSystem run(NextflowLakeFSFileSystemProvider provider, String session) {
        def fs = new NextflowLakeFSFileSystem(provider, URI.create("lakefs://${REPO}/${base}"), REPO, base)
        fs.beginRunBranch(session, NextflowLakeFSFileSystem.newRunId())
        return fs
    }

    private boolean onBranch(String branch, String objectPath) {
        try { objectsApi.statObject(REPO, branch, objectPath).execute(); return true }
        catch (io.lakefs.clients.sdk.ApiException e) { if (e.code == 404) return false; throw e }
    }

    private boolean branchExists(String name) {
        try { branchesApi.getBranch(REPO, name).execute(); return true }
        catch (io.lakefs.clients.sdk.ApiException e) { if (e.code == 404) return false; throw e }
    }

    def 'two runs on one branch commit without interfering, and the branch ends clean with the work of both'() {
        given:
        def provider = provider()
        def prefix = "runbranch-test-${System.currentTimeMillis()}"
        def runA = run(provider, sessions[0])
        def runB = run(provider, sessions[1])

        when: 'both write, in parallel, their own task directories and one identical file'
        def pool = Executors.newFixedThreadPool(8)
        def writes = [[runA, 'a'], [runB, 'b']].collectMany { pair ->
            def fs = (NextflowLakeFSFileSystem) pair[0]; def tag = pair[1]
            (1..6).collect { i ->
                pool.submit({ Files.write(new NextflowLakeFSPath(fs, "${prefix}/run-${tag}/task${i}/out.txt"), "data ${tag}${i}\n".bytes) } as Callable)
            } + [pool.submit({ Files.write(new NextflowLakeFSPath(fs, "${prefix}/shared/out.txt"), 'identical\n'.bytes) } as Callable)]
        }
        writes*.get()

        then: 'a run reads its own work through the named branch path, the shared branch has none of it'
        Files.exists(new NextflowLakeFSPath(runA, "${prefix}/run-a/task1/out.txt"))
        !Files.exists(new NextflowLakeFSPath(runA, "${prefix}/run-b/task1/out.txt"))
        new NextflowLakeFSPath(runA, "${prefix}/run-a/task1/out.txt").toUriString() == "lakefs://${REPO}/${base}/${prefix}/run-a/task1/out.txt"
        !onBranch(base, "${prefix}/run-a/task1/out.txt")
        !onBranch(base, "${prefix}/run-b/task1/out.txt")

        when: 'both finish at the same moment'
        def runBranchA = runA.apiRef(), runBranchB = runB.apiRef()
        def results = [pool.submit({ runA.commitRunBranch('run a') } as Callable), pool.submit({ runB.commitRunBranch('run b') } as Callable)]*.get()
        pool.shutdown()

        then: 'both are merged'
        results.every { it }
        (1..6).every { onBranch(base, "${prefix}/run-a/task${it}/out.txt") && onBranch(base, "${prefix}/run-b/task${it}/out.txt") }
        onBranch(base, "${prefix}/shared/out.txt")

        and: 'the shared branch has no uncommitted changes and the run branches are gone'
        branchesApi.diffBranch(REPO, base).execute().results.isEmpty()
        !branchExists(runBranchA)
        !branchExists(runBranchB)
    }

    def 'two runs of the same session: one finishing does not take the branch from the other'() {
        given: 'two runs launched with the same -resume session id on the same branch (a shared cache)'
        def provider = provider()
        def prefix = "runbranch-same-session-${System.currentTimeMillis()}"
        def runA = run(provider, sessions[2])
        def runB = run(provider, sessions[2])
        def runBranchA = runA.apiRef(), runBranchB = runB.apiRef()
        Files.write(new NextflowLakeFSPath(runA, "${prefix}/a.txt"), 'a\n'.bytes)
        Files.write(new NextflowLakeFSPath(runB, "${prefix}/b1.txt"), 'b1\n'.bytes)

        expect:
        runBranchA != runBranchB

        when: 'the first run finishes while the second is still running'
        runA.commitRunBranch('run a')

        and: 'the second keeps writing and reading on its own branch'
        Files.write(new NextflowLakeFSPath(runB, "${prefix}/b2.txt"), 'b2\n'.bytes)

        then:
        Files.exists(new NextflowLakeFSPath(runB, "${prefix}/b1.txt"))
        branchExists(runBranchB)
        !branchExists(runBranchA)

        when:
        runB.commitRunBranch('run b')

        then:
        onBranch(base, "${prefix}/a.txt")
        onBranch(base, "${prefix}/b1.txt")
        onBranch(base, "${prefix}/b2.txt")
        !branchExists(runBranchB)
    }

    def 'two runs of the same session that run the same task both merge their work dir; the first copy stays'() {
        given: 'two runs of one session, each with the work dir merge strategy, writing the same task directory'
        def provider = provider()
        def prefix = "runbranch-same-task-${System.currentTimeMillis()}"
        def runA = run(provider, sessions[5])
        def runB = run(provider, sessions[5])
        [runA, runB]*.mergeStrategy = NextflowLakeFSFileSystem.WORK_DIR_MERGE_STRATEGY
        Files.write(new NextflowLakeFSPath(runA, "${prefix}/ab/cdef/.command.log"), 'run a log\n'.bytes)
        Files.write(new NextflowLakeFSPath(runB, "${prefix}/ab/cdef/.command.log"), 'run b log\n'.bytes)
        Files.write(new NextflowLakeFSPath(runB, "${prefix}/12/3456/out.txt"), 'only b\n'.bytes)
        runA.mergeRetryDelayMillis = 1
        runB.mergeRetryDelayMillis = 1

        when:
        runA.commitRunBranch('run a')
        runB.commitRunBranch('run b')

        then: 'no conflict: the copy already merged stays, the rest of run b is merged'
        noExceptionThrown()
        objectsApi.getObject(REPO, base, "${prefix}/ab/cdef/.command.log").execute().text == 'run a log\n'
        onBranch(base, "${prefix}/12/3456/out.txt")
    }

    def 'a merge that cannot be done leaves a visible branch with the work of the run'() {
        given:
        def provider = provider()
        def prefix = "runbranch-failed-${System.currentTimeMillis()}"
        def fs = run(provider, sessions[3])
        fs.mergeRetryDelayMillis = 1
        Files.write(new NextflowLakeFSPath(fs, "${prefix}/task1/out.txt"), 'work\n'.bytes)
        and: 'the branch it merges into has uncommitted changes (another run writing directly): lakeFS refuses the merge'
        objectsApi.uploadObject(REPO, base, "${prefix}/dirty.txt").content(java.nio.file.Files.createTempFile('d', '.txt').toFile()).execute()
        def runName = fs.apiRef()

        when:
        fs.commitRunBranch('will not merge')

        then:
        def e = thrown(IOException)
        e.message.contains(runName + '-failed')

        and: 'the visible branch is where the hidden one is, and is listed without asking for hidden branches'
        branchesApi.getBranch(REPO, runName + '-failed').execute().commitId == branchesApi.getBranch(REPO, runName).execute().commitId
        branchesApi.listBranches(REPO).prefix('nf-').amount(100).execute().results*.id.contains(runName + '-failed')
        !branchesApi.listBranches(REPO).prefix('nf-').amount(100).execute().results*.id.contains(runName)
        onBranch(runName + '-failed', "${prefix}/task1/out.txt")
        !onBranch(base, "${prefix}/task1/out.txt")
    }

    def 'a discarded run branch is gone and its work never reaches the named branch'() {
        given:
        def provider = provider()
        def prefix = "runbranch-discard-${System.currentTimeMillis()}"
        def fs = run(provider, sessions[4])
        def runBranch = fs.apiRef()
        Files.write(new NextflowLakeFSPath(fs, "${prefix}/x.txt"), 'x\n'.bytes)

        expect:
        fs.discardRunBranch()
        !branchExists(runBranch)
        !onBranch(base, "${prefix}/x.txt")
    }
}
