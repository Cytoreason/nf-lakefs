package nextflow.lakefs

import nextflow.Session
import nextflow.exception.AbortOperationException
import nextflow.script.ScriptBinding
import spock.lang.Specification

import java.nio.file.Paths

class LakeFSObserverSpec extends Specification {

    private NextflowLakeFSPath lakeFSPath(LakeFSSDKClient mockClient, String repository = 'my-repo', String branch = 'my-branch') {
        def provider = new NextflowLakeFSFileSystemProvider()
        provider.lakeFSClient = mockClient
        def fs = new NextflowLakeFSFileSystem(provider, URI.create("lakefs://$repository/$branch/"), repository, branch)
        return new NextflowLakeFSPath(fs, '')
    }

    def 'onFlowCreate should not throw when params.lakefs_commit_message is missing: the message is generated'() {
        given:
        def observer = new LakeFSObserver()
        def session = Mock(Session) { getParams() >> new ScriptBinding.ParamsMap([:]) }

        when:
        observer.onFlowCreate(session)

        then:
        noExceptionThrown()
    }

    def 'the generated commit message names the run, the pipeline, its revision and the session'() {
        expect:
        LakeFSObserver.generatedCommitMessage(runName, pipeline, revision, session) == expected

        where:
        runName       | pipeline        | revision | session | expected
        'happy_euler' | 'org/pipeline'  | 'v1.2'   | 'abc'   | "Nextflow run 'happy_euler' of org/pipeline@v1.2 (session abc)"
        'happy_euler' | 'main.nf'       | null     | 'abc'   | "Nextflow run 'happy_euler' of main.nf (session abc)"
        'happy_euler' | null            | null     | 'abc'   | "Nextflow run 'happy_euler' (session abc)"
        null          | null            | null     | null    | 'Nextflow run'
    }

    def 'onFlowCreate should not throw when params.lakefs_commit_message is present'() {
        given:
        def observer = new LakeFSObserver()
        def session = Mock(Session) { getParams() >> new ScriptBinding.ParamsMap([lakefs_commit_message: 'hello']) }

        when:
        observer.onFlowCreate(session)

        then:
        noExceptionThrown()
    }

    def 'onFlowComplete should skip when the workflow did not succeed'() {
        given:
        def observer = new LakeFSObserver()
        def mockClient = Mock(LakeFSSDKClient)
        def session = Mock(Session) {
            getParams() >> new ScriptBinding.ParamsMap([lakefs_commit_message: 'hello'])
            isSuccess() >> false
            getOutputDir() >> lakeFSPath(mockClient)
        }
        observer.onFlowCreate(session)

        when:
        observer.onFlowComplete()

        then:
        0 * mockClient.commit(*_)
    }

    def 'onFlowComplete should skip when the output dir is not a lakefs:// path'() {
        given:
        def observer = new LakeFSObserver()
        def session = Mock(Session) {
            getParams() >> new ScriptBinding.ParamsMap([lakefs_commit_message: 'hello'])
            isSuccess() >> true
            getOutputDir() >> Paths.get('/tmp/results')
        }
        observer.onFlowCreate(session)

        when:
        observer.onFlowComplete()

        then:
        noExceptionThrown()
    }

    def 'onFlowComplete commits with a generated message when params.lakefs_commit_message is missing'() {
        given:
        def observer = new LakeFSObserver()
        def mockClient = Mock(LakeFSSDKClient)
        def session = Mock(Session) {
            getParams() >> new ScriptBinding.ParamsMap([:])
            isSuccess() >> true
            getRunName() >> 'happy_euler'
            getOutputDir() >> lakeFSPath(mockClient)
        }
        observer.onFlowCreate(session)

        when:
        observer.onFlowComplete()

        then:
        1 * mockClient.commit('my-repo', 'my-branch', "Nextflow run 'happy_euler'") >> 'c'
    }

    def 'onFlowComplete should commit the branch backing the output dir when the workflow succeeded'() {
        given:
        def observer = new LakeFSObserver()
        def mockClient = Mock(LakeFSSDKClient)
        def session = Mock(Session) {
            getParams() >> new ScriptBinding.ParamsMap([lakefs_commit_message: 'my commit message'])
            isSuccess() >> true
            getOutputDir() >> lakeFSPath(mockClient, 'my-repo', 'my-branch')
        }
        observer.onFlowCreate(session)

        when:
        observer.onFlowComplete()

        then:
        1 * mockClient.commit('my-repo', 'my-branch', 'my commit message') >> 'commit-id-789'
    }

    // ---- autoCommit runs on a private branch (see LakeFSRunBranchSpec) ----

    private static final String SESSION_ID = '11111111-2222-3333-4444-555555555555'
    private static final String RUN_ID = 'r1r2r3r4'

    private static String runBranch(String branch) { "nf-${SESSION_ID}-${branch}-${RUN_ID}".toString() }

    /** An observer whose run id is known, so run branch names can be checked. */
    private static LakeFSObserver observerWith(boolean commitOutputDir, boolean commitWorkDir) {
        def observer = new LakeFSObserver(commitOutputDir, commitWorkDir)
        observer.runId = RUN_ID
        return observer
    }

    private NextflowLakeFSPath pathOn(NextflowLakeFSFileSystemProvider provider, String repository, String branch, String objectPath = '') {
        return new NextflowLakeFSPath(fileSystemFor(provider, repository, branch), objectPath)
    }

    private final Map<String, NextflowLakeFSFileSystem> fileSystems = [:]

    /** One file system per repository and branch, as the provider keeps them. */
    private NextflowLakeFSFileSystem fileSystemFor(NextflowLakeFSFileSystemProvider provider, String repository, String branch) {
        fileSystems.computeIfAbsent("$repository/$branch".toString(), { k ->
            new NextflowLakeFSFileSystem(provider, URI.create("lakefs://$repository/$branch/"), repository, branch) })
    }

    private NextflowLakeFSFileSystemProvider providerWith(LakeFSSDKClient client) {
        def provider = new NextflowLakeFSFileSystemProvider()
        provider.lakeFSClient = client
        return provider
    }

    def 'onFlowCreate starts a run branch for the output dir and the work dir'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerWith(client)
        def session = Mock(Session) {
            getParams() >> new ScriptBinding.ParamsMap([lakefs_commit_message: 'hello'])
            getUniqueId() >> UUID.fromString(SESSION_ID)
            getOutputDir() >> pathOn(provider, 'repo', 'out')
            getBucketDir() >> pathOn(provider, 'repo', 'work', 'runs/x')
            getWorkDir() >> Paths.get('/tmp/work')
        }

        when:
        observerWith(true, true).onFlowCreate(session)

        then:
        1 * client.createHiddenBranch('repo', runBranch('out'), 'out')
        1 * client.createHiddenBranch('repo', runBranch('work'), 'work')
        fileSystemFor(provider, 'repo', 'out').apiRef() == runBranch('out')
        fileSystemFor(provider, 'repo', 'work').apiRef() == runBranch('work')
    }

    def 'an output dir and a work dir on the same branch share one run branch, finished once'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerWith(client)
        def session = Mock(Session) {
            getParams() >> new ScriptBinding.ParamsMap([lakefs_commit_message: 'hello'])
            getUniqueId() >> UUID.fromString(SESSION_ID)
            isSuccess() >> true
            getOutputDir() >> pathOn(provider, 'repo', 'main', 'results')
            getBucketDir() >> null
            getWorkDir() >> pathOn(provider, 'repo', 'main', 'work')
        }
        def observer = observerWith(true, true)

        when:
        observer.onFlowCreate(session)
        observer.onFlowComplete()

        then:
        1 * client.createHiddenBranch('repo', runBranch('main'), 'main')
        1 * client.commit('repo', runBranch('main'), 'hello') >> 'c'
        1 * client.merge('repo', runBranch('main'), 'main', 'hello') >> 'm'
        1 * client.deleteBranch('repo', runBranch('main'))
        0 * client.commit('repo', 'main', _)
    }

    def 'on success every run branch is committed, merged and deleted'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerWith(client)
        def session = Mock(Session) {
            getParams() >> new ScriptBinding.ParamsMap([lakefs_commit_message: 'hello'])
            getUniqueId() >> UUID.fromString(SESSION_ID)
            isSuccess() >> true
            getOutputDir() >> pathOn(provider, 'repo', 'out')
            getBucketDir() >> pathOn(provider, 'repo', 'work', 'runs/x')
        }
        def observer = observerWith(true, true)
        observer.onFlowCreate(session)

        when:
        observer.onFlowComplete()

        then:
        1 * client.commit('repo', runBranch('out'), 'hello') >> 'c1'
        1 * client.merge('repo', runBranch('out'), 'out', 'hello') >> 'm1'
        1 * client.deleteBranch('repo', runBranch('out'))
        1 * client.commit('repo', runBranch('work'), 'hello') >> 'c2'
        1 * client.merge('repo', runBranch('work'), 'work', 'hello', 'dest-wins') >> 'm2'
        1 * client.deleteBranch('repo', runBranch('work'))
    }

    def 'a failed run merges its work dir and discards its output dir'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerWith(client)
        def session = Mock(Session) {
            getParams() >> new ScriptBinding.ParamsMap([lakefs_commit_message: 'hello'])
            getUniqueId() >> UUID.fromString(SESSION_ID)
            isSuccess() >> false
            getOutputDir() >> pathOn(provider, 'repo', 'out')
            getBucketDir() >> pathOn(provider, 'repo', 'work')
        }
        def observer = observerWith(true, true)
        observer.onFlowCreate(session)

        when:
        observer.onFlowComplete()

        then:
        1 * client.commit('repo', runBranch('work'), 'hello (failed run)') >> 'c'
        1 * client.merge('repo', runBranch('work'), 'work', 'hello (failed run)', 'dest-wins') >> 'm'
        1 * client.deleteBranch('repo', runBranch('work'))
        1 * client.deleteBranch('repo', runBranch('out'))
        0 * client.commit('repo', runBranch('out'), _)
        0 * client.merge('repo', _, 'out', _)
        !fileSystemFor(provider, 'repo', 'out').hasRunBranch()
        !fileSystemFor(provider, 'repo', 'work').hasRunBranch()
    }

    def 'a failed run whose output and work dir share a branch discards it'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerWith(client)
        def session = Mock(Session) {
            getParams() >> new ScriptBinding.ParamsMap([lakefs_commit_message: 'hello'])
            getUniqueId() >> UUID.fromString(SESSION_ID)
            isSuccess() >> false
            getOutputDir() >> pathOn(provider, 'repo', 'main', 'results')
            getBucketDir() >> pathOn(provider, 'repo', 'main', 'work')
        }
        def observer = observerWith(commitOutputDir, true)
        observer.onFlowCreate(session)

        when:
        observer.onFlowComplete()

        then:
        1 * client.deleteBranch('repo', runBranch('main'))
        0 * client.commit(*_)
        0 * client.merge(*_)

        where: 'also when only the work dir is committed: the output dir is on that branch'
        commitOutputDir << [true, false]
    }

    def 'a failed run whose work dir cannot be merged keeps it visible and does not throw'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerWith(client)
        def session = Mock(Session) {
            getParams() >> new ScriptBinding.ParamsMap([lakefs_commit_message: 'hello'])
            getUniqueId() >> UUID.fromString(SESSION_ID)
            isSuccess() >> false
            getOutputDir() >> Paths.get('/tmp/out')
            getBucketDir() >> pathOn(provider, 'repo', 'work')
        }
        def observer = observerWith(false, true)
        observer.onFlowCreate(session)
        fileSystemFor(provider, 'repo', 'work').mergeRetryDelayMillis = 1

        when:
        observer.onFlowComplete()

        then:
        1 * client.commit('repo', runBranch('work'), 'hello (failed run)') >> 'c'
        _ * client.merge('repo', runBranch('work'), 'work', _, 'dest-wins') >> { throw new io.lakefs.clients.sdk.ApiException(409, 'conflict') }
        _ * client.branchExists('repo', runBranch('work') + '-failed') >> false
        1 * client.createBranch('repo', runBranch('work') + '-failed', runBranch('work'))
        0 * client.deleteBranch('repo', runBranch('work'))
        noExceptionThrown()
    }

    def 'a failed run that wrote nothing to its work dir deletes the run branch quietly'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerWith(client)
        def noChanges = { new io.lakefs.clients.sdk.ApiException(400, 'Bad Request', [:], '{"message":"commit: no changes"}') }
        def session = Mock(Session) {
            getParams() >> new ScriptBinding.ParamsMap([lakefs_commit_message: 'hello'])
            getUniqueId() >> UUID.fromString(SESSION_ID)
            isSuccess() >> false
            getOutputDir() >> Paths.get('/tmp/out')
            getBucketDir() >> pathOn(provider, 'repo', 'work')
        }
        def observer = observerWith(false, true)
        observer.onFlowCreate(session)

        when:
        observer.onFlowComplete()

        then:
        1 * client.commit('repo', runBranch('work'), 'hello (failed run)') >> { throw noChanges() }
        1 * client.merge('repo', runBranch('work'), 'work', 'hello (failed run)', 'dest-wins') >> { throw noChanges() }
        1 * client.deleteBranch('repo', runBranch('work'))
        noExceptionThrown()
    }

    def 'every run branch of one run carries the same run id'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerWith(client)
        def session = Mock(Session) {
            getParams() >> new ScriptBinding.ParamsMap([lakefs_commit_message: 'hello'])
            getUniqueId() >> UUID.fromString(SESSION_ID)
            getOutputDir() >> pathOn(provider, 'repo', 'out')
            getBucketDir() >> pathOn(provider, 'repo', 'work')
        }
        def observer = new LakeFSObserver(true, true)

        when:
        observer.onFlowCreate(session)

        then:
        observer.runId ==~ /[0-9a-f]{8}/
        fileSystemFor(provider, 'repo', 'out').apiRef() == "nf-${SESSION_ID}-out-${observer.runId}"
        fileSystemFor(provider, 'repo', 'work').apiRef() == "nf-${SESSION_ID}-work-${observer.runId}"
    }

    def 'a work dir run branch merges with dest-wins, an output dir run branch with a plain merge'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerWith(client)
        def session = Mock(Session) {
            getParams() >> new ScriptBinding.ParamsMap([lakefs_commit_message: 'hello'])
            getUniqueId() >> UUID.fromString(SESSION_ID)
            getOutputDir() >> pathOn(provider, 'repo', 'out')
            getBucketDir() >> pathOn(provider, 'repo', 'work')
        }

        when:
        observerWith(true, true).onFlowCreate(session)

        then:
        fileSystemFor(provider, 'repo', 'work').mergeStrategy == 'dest-wins'
        fileSystemFor(provider, 'repo', 'out').mergeStrategy == null
    }

    def 'a branch holding the output dir and the work dir merges with a plain merge'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerWith(client)
        def session = Mock(Session) {
            getParams() >> new ScriptBinding.ParamsMap([lakefs_commit_message: 'hello'])
            getUniqueId() >> UUID.fromString(SESSION_ID)
            getOutputDir() >> pathOn(provider, 'repo', 'main', 'results')
            getBucketDir() >> pathOn(provider, 'repo', 'main', 'work')
        }

        when:
        observerWith(true, true).onFlowCreate(session)

        then:
        fileSystemFor(provider, 'repo', 'main').mergeStrategy == null
    }

    def 'a failure to finish one run branch does not stop the other'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerWith(client)
        def session = Mock(Session) {
            getParams() >> new ScriptBinding.ParamsMap([lakefs_commit_message: 'hello'])
            getUniqueId() >> UUID.fromString(SESSION_ID)
            isSuccess() >> true
            getOutputDir() >> pathOn(provider, 'repo', 'out')
            getBucketDir() >> pathOn(provider, 'repo', 'work')
        }
        def observer = observerWith(true, true)
        observer.onFlowCreate(session)

        when:
        observer.onFlowComplete()

        then:
        1 * client.commit('repo', runBranch('out'), 'hello') >> { throw new io.lakefs.clients.sdk.ApiException(500, 'boom') }
        1 * client.commit('repo', runBranch('work'), 'hello') >> 'c2'
        1 * client.merge('repo', runBranch('work'), 'work', 'hello', 'dest-wins') >> 'm2'
        noExceptionThrown()
    }

    // ---- output dir and work dir are switched separately (autoCommit / autoCommitWorkDir) ----

    def 'output #output, work dir #workDir: run branches for #expected'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerWith(client)
        def session = Mock(Session) {
            getParams() >> new ScriptBinding.ParamsMap([lakefs_commit_message: 'hello'])
            getUniqueId() >> UUID.fromString(SESSION_ID)
            getOutputDir() >> pathOn(provider, 'repo', 'out')
            getBucketDir() >> pathOn(provider, 'repo', 'work')
        }

        when:
        observerWith(output, workDir).onFlowCreate(session)

        then:
        fileSystemFor(provider, 'repo', 'out').hasRunBranch() == ('out' in expected)
        fileSystemFor(provider, 'repo', 'work').hasRunBranch() == ('work' in expected)

        where:
        output | workDir | expected
        true   | true    | ['out', 'work']
        true   | false   | ['out']
        false  | true    | ['work']
        false  | false   | []
    }

    def 'only the switched on directory is committed'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerWith(client)
        def session = Mock(Session) {
            getParams() >> new ScriptBinding.ParamsMap([lakefs_commit_message: 'hello'])
            getUniqueId() >> UUID.fromString(SESSION_ID)
            isSuccess() >> true
            getOutputDir() >> pathOn(provider, 'repo', 'out')
            getBucketDir() >> pathOn(provider, 'repo', 'work')
        }
        def observer = observerWith(false, true)
        observer.onFlowCreate(session)

        when:
        observer.onFlowComplete()

        then:
        1 * client.commit('repo', runBranch('work'), 'hello') >> 'c'
        1 * client.merge('repo', runBranch('work'), 'work', 'hello', 'dest-wins') >> 'm'
        0 * client.commit('repo', { it.endsWith('out') }, _)
        0 * client.merge('repo', _, 'out', _)
    }

    def 'both directories on one branch: the branch is committed when either is switched on'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerWith(client)
        def session = Mock(Session) {
            getParams() >> new ScriptBinding.ParamsMap([lakefs_commit_message: 'hello'])
            getUniqueId() >> UUID.fromString(SESSION_ID)
            isSuccess() >> true
            getOutputDir() >> pathOn(provider, 'repo', 'main', 'results')
            getBucketDir() >> pathOn(provider, 'repo', 'main', 'work')
        }
        def observer = observerWith(false, true)
        observer.onFlowCreate(session)

        when:
        observer.onFlowComplete()

        then:
        1 * client.commit('repo', runBranch('main'), 'hello') >> 'c'
        1 * client.merge('repo', runBranch('main'), 'main', 'hello') >> 'm'
    }

    def 'a branch that has nothing to commit is not an error'() {
        given: 'no session id, so the named branch is committed directly'
        def client = Mock(LakeFSSDKClient)
        def provider = providerWith(client)
        def session = Mock(Session) {
            getParams() >> new ScriptBinding.ParamsMap([lakefs_commit_message: 'hello'])
            isSuccess() >> true
            getOutputDir() >> pathOn(provider, 'repo', 'out')
        }
        def observer = observerWith(true, true)
        observer.onFlowCreate(session)

        when:
        observer.onFlowComplete()

        then:
        1 * client.commit('repo', 'out', 'hello') >> { throw new io.lakefs.clients.sdk.ApiException(400, 'Bad Request', [:], '{"message":"commit: no changes"}') }
        noExceptionThrown()
    }
}
