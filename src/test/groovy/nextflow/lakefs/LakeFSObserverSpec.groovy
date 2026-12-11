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
        new LakeFSObserver(true, true).onFlowCreate(session)

        then:
        1 * client.branchExists('repo', "nf-${SESSION_ID}-out") >> false
        1 * client.createHiddenBranch('repo', "nf-${SESSION_ID}-out", 'out')
        1 * client.branchExists('repo', "nf-${SESSION_ID}-work") >> false
        1 * client.createHiddenBranch('repo', "nf-${SESSION_ID}-work", 'work')
        fileSystemFor(provider, 'repo', 'out').apiRef() == "nf-${SESSION_ID}-out"
        fileSystemFor(provider, 'repo', 'work').apiRef() == "nf-${SESSION_ID}-work"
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
        def observer = new LakeFSObserver(true, true)

        when:
        observer.onFlowCreate(session)
        observer.onFlowComplete()

        then:
        1 * client.branchExists('repo', "nf-${SESSION_ID}-main") >> false
        1 * client.createHiddenBranch('repo', "nf-${SESSION_ID}-main", 'main')
        1 * client.commit('repo', "nf-${SESSION_ID}-main", 'hello') >> 'c'
        1 * client.merge('repo', "nf-${SESSION_ID}-main", 'main', 'hello') >> 'm'
        1 * client.deleteBranch('repo', "nf-${SESSION_ID}-main")
        0 * client.commit('repo', 'main', _)
    }

    def 'on success every run branch is committed, merged and deleted'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerWith(client)
        client.branchExists(*_) >> false
        def session = Mock(Session) {
            getParams() >> new ScriptBinding.ParamsMap([lakefs_commit_message: 'hello'])
            getUniqueId() >> UUID.fromString(SESSION_ID)
            isSuccess() >> true
            getOutputDir() >> pathOn(provider, 'repo', 'out')
            getBucketDir() >> pathOn(provider, 'repo', 'work', 'runs/x')
        }
        def observer = new LakeFSObserver(true, true)
        observer.onFlowCreate(session)

        when:
        observer.onFlowComplete()

        then:
        1 * client.commit('repo', "nf-${SESSION_ID}-out", 'hello') >> 'c1'
        1 * client.merge('repo', "nf-${SESSION_ID}-out", 'out', 'hello') >> 'm1'
        1 * client.deleteBranch('repo', "nf-${SESSION_ID}-out")
        1 * client.commit('repo', "nf-${SESSION_ID}-work", 'hello') >> 'c2'
        1 * client.merge('repo', "nf-${SESSION_ID}-work", 'work', 'hello') >> 'm2'
        1 * client.deleteBranch('repo', "nf-${SESSION_ID}-work")
    }

    def 'a failed run keeps its run branches, nothing is committed or merged'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerWith(client)
        client.branchExists(*_) >> false
        client.hasUncommittedChanges(*_) >> true   // the run wrote something
        def session = Mock(Session) {
            getParams() >> new ScriptBinding.ParamsMap([lakefs_commit_message: 'hello'])
            getUniqueId() >> UUID.fromString(SESSION_ID)
            isSuccess() >> false
            getOutputDir() >> pathOn(provider, 'repo', 'out')
        }
        def observer = new LakeFSObserver(true, true)
        observer.onFlowCreate(session)

        when:
        observer.onFlowComplete()

        then:
        0 * client.commit(*_)
        0 * client.merge(*_)
        0 * client.deleteBranch(*_)
        fileSystemFor(provider, 'repo', 'out').hasRunBranch()
    }

    def 'a failure to finish one run branch does not stop the other'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerWith(client)
        client.branchExists(*_) >> false
        def session = Mock(Session) {
            getParams() >> new ScriptBinding.ParamsMap([lakefs_commit_message: 'hello'])
            getUniqueId() >> UUID.fromString(SESSION_ID)
            isSuccess() >> true
            getOutputDir() >> pathOn(provider, 'repo', 'out')
            getBucketDir() >> pathOn(provider, 'repo', 'work')
        }
        def observer = new LakeFSObserver(true, true)
        observer.onFlowCreate(session)

        when:
        observer.onFlowComplete()

        then:
        1 * client.commit('repo', "nf-${SESSION_ID}-out", 'hello') >> { throw new io.lakefs.clients.sdk.ApiException(500, 'boom') }
        1 * client.commit('repo', "nf-${SESSION_ID}-work", 'hello') >> 'c2'
        1 * client.merge('repo', "nf-${SESSION_ID}-work", 'work', 'hello') >> 'm2'
        noExceptionThrown()
    }

    // ---- output dir and work dir are switched separately (autoCommit / autoCommitWorkDir) ----

    def 'output #output, work dir #workDir: run branches for #expected'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerWith(client)
        client.branchExists(*_) >> false
        def session = Mock(Session) {
            getParams() >> new ScriptBinding.ParamsMap([lakefs_commit_message: 'hello'])
            getUniqueId() >> UUID.fromString(SESSION_ID)
            getOutputDir() >> pathOn(provider, 'repo', 'out')
            getBucketDir() >> pathOn(provider, 'repo', 'work')
        }

        when:
        new LakeFSObserver(output, workDir).onFlowCreate(session)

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
        client.branchExists(*_) >> false
        def session = Mock(Session) {
            getParams() >> new ScriptBinding.ParamsMap([lakefs_commit_message: 'hello'])
            getUniqueId() >> UUID.fromString(SESSION_ID)
            isSuccess() >> true
            getOutputDir() >> pathOn(provider, 'repo', 'out')
            getBucketDir() >> pathOn(provider, 'repo', 'work')
        }
        def observer = new LakeFSObserver(false, true)
        observer.onFlowCreate(session)

        when:
        observer.onFlowComplete()

        then:
        1 * client.commit('repo', "nf-${SESSION_ID}-work", 'hello') >> 'c'
        1 * client.merge('repo', "nf-${SESSION_ID}-work", 'work', 'hello') >> 'm'
        0 * client.commit('repo', { it.endsWith('out') }, _)
        0 * client.merge('repo', _, 'out', _)
    }

    def 'both directories on one branch: the branch is committed when either is switched on'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerWith(client)
        client.branchExists(*_) >> false
        def session = Mock(Session) {
            getParams() >> new ScriptBinding.ParamsMap([lakefs_commit_message: 'hello'])
            getUniqueId() >> UUID.fromString(SESSION_ID)
            isSuccess() >> true
            getOutputDir() >> pathOn(provider, 'repo', 'main', 'results')
            getBucketDir() >> pathOn(provider, 'repo', 'main', 'work')
        }
        def observer = new LakeFSObserver(false, true)
        observer.onFlowCreate(session)

        when:
        observer.onFlowComplete()

        then:
        1 * client.commit('repo', "nf-${SESSION_ID}-main", 'hello') >> 'c'
        1 * client.merge('repo', "nf-${SESSION_ID}-main", 'main', 'hello') >> 'm'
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
        def observer = new LakeFSObserver(true, true)
        observer.onFlowCreate(session)

        when:
        observer.onFlowComplete()

        then:
        1 * client.commit('repo', 'out', 'hello') >> { throw new io.lakefs.clients.sdk.ApiException(400, 'Bad Request', [:], '{"message":"commit: no changes"}') }
        noExceptionThrown()
    }

    def 'a failed run that wrote nothing deletes its run branches'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerWith(client)
        client.branchExists(*_) >> false
        def session = Mock(Session) {
            getParams() >> new ScriptBinding.ParamsMap([lakefs_commit_message: 'hello'])
            getUniqueId() >> UUID.fromString(SESSION_ID)
            isSuccess() >> false
            getOutputDir() >> pathOn(provider, 'repo', 'out')
            getBucketDir() >> pathOn(provider, 'repo', 'work')
        }
        def observer = new LakeFSObserver(true, true)
        observer.onFlowCreate(session)

        when:
        observer.onFlowComplete()

        then:
        _ * client.hasUncommittedChanges(*_) >> false
        _ * client.hasChangesSince(*_) >> false
        1 * client.deleteBranch('repo', "nf-${SESSION_ID}-out")
        1 * client.deleteBranch('repo', "nf-${SESSION_ID}-work")
        0 * client.commit(*_)
        0 * client.merge(*_)
    }
}
