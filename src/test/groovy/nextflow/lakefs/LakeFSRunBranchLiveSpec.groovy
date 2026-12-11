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
    @Shared List<String> sessions = (1..7).collect { UUID.randomUUID().toString() }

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
        ([base] + sessions.collect { NextflowLakeFSFileSystem.runBranchName(it, base) } + sessions.collect { NextflowLakeFSFileSystem.runBranchName(it, base) + '-failed' }).each {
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
        fs.beginRunBranch(session)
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
        def results = [pool.submit({ runA.commitRunBranch('run a') } as Callable), pool.submit({ runB.commitRunBranch('run b') } as Callable)]*.get()
        pool.shutdown()

        then: 'both are merged'
        results.every { it }
        (1..6).every { onBranch(base, "${prefix}/run-a/task${it}/out.txt") && onBranch(base, "${prefix}/run-b/task${it}/out.txt") }
        onBranch(base, "${prefix}/shared/out.txt")

        and: 'the shared branch has no uncommitted changes and the run branches are gone'
        branchesApi.diffBranch(REPO, base).execute().results.isEmpty()
        !branchExists(NextflowLakeFSFileSystem.runBranchName(sessions[0], base))
        !branchExists(NextflowLakeFSFileSystem.runBranchName(sessions[1], base))
    }

    def 'a run that did not finish keeps its work, and the same session finds it again'() {
        given:
        def provider = provider()
        def prefix = "runbranch-resume-${System.currentTimeMillis()}"
        def failed = run(provider, sessions[2])
        Files.write(new NextflowLakeFSPath(failed, "${prefix}/task1/out.txt"), 'kept\n'.bytes)

        when: 'the run is resumed (a new process, the same session id)'
        def resumed = run(provider, sessions[2])

        then:
        Files.exists(new NextflowLakeFSPath(resumed, "${prefix}/task1/out.txt"))
        !onBranch(base, "${prefix}/task1/out.txt")

        when:
        resumed.commitRunBranch('resumed run')

        then:
        onBranch(base, "${prefix}/task1/out.txt")
        !branchExists(NextflowLakeFSFileSystem.runBranchName(sessions[2], base))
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
        def runName = NextflowLakeFSFileSystem.runBranchName(sessions[3], base)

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

    def 'a failed run that wrote nothing leaves no run branch; one with work or commits keeps it'() {
        given:
        def provider = provider()
        def prefix = "runbranch-discard-${System.currentTimeMillis()}"
        def empty = run(provider, sessions[4])
        def uncommitted = run(provider, sessions[5])
        Files.write(new NextflowLakeFSPath(uncommitted, "${prefix}/u.txt"), 'u\n'.bytes)
        def committed = run(provider, sessions[6])
        Files.write(new NextflowLakeFSPath(committed, "${prefix}/c.txt"), 'c\n'.bytes)
        provider.lakeFSClient.commit(REPO, committed.apiRef(), 'an earlier attempt')

        expect:
        empty.discardRunBranchIfEmpty()
        !branchExists(NextflowLakeFSFileSystem.runBranchName(sessions[4], base))
        !uncommitted.discardRunBranchIfEmpty()
        branchExists(NextflowLakeFSFileSystem.runBranchName(sessions[5], base))
        !committed.discardRunBranchIfEmpty()
        branchExists(NextflowLakeFSFileSystem.runBranchName(sessions[6], base))
    }
}
