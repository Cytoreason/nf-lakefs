package nextflow.lakefs

import io.lakefs.clients.sdk.ApiException
import io.lakefs.clients.sdk.model.ObjectStats
import spock.lang.Specification

/**
 * With autoCommit a run works on a private (hidden) branch created from the branch the pipeline named, and the
 * plugin commits it, merges it into the named branch and deletes it at the end. The paths keep the name the
 * pipeline gave; only the lakeFS calls go to the run branch.
 */
class LakeFSRunBranchSpec extends Specification {

    private static final String SESSION = '11111111-2222-3333-4444-555555555555'
    private static final String RUN = 'nf-' + SESSION + '-work'

    private NextflowLakeFSFileSystemProvider provider(LakeFSSDKClient client) {
        def provider = new NextflowLakeFSFileSystemProvider()
        provider.lakeFSClient = client
        provider.transferMode = NextflowLakeFSFileSystemProvider.TransferMode.physicalPath
        return provider
    }

    private NextflowLakeFSFileSystem fileSystem(LakeFSSDKClient client, String ref = 'work') {
        new NextflowLakeFSFileSystem(provider(client), URI.create("lakefs://repo/${ref}"), 'repo', ref)
    }

    def 'the run branch name is made of the session and the named branch'() {
        expect:
        NextflowLakeFSFileSystem.runBranchName(SESSION, 'work') == RUN
    }

    def 'without a run branch the lakeFS calls use the named branch'() {
        given:
        def fs = fileSystem(Mock(LakeFSSDKClient))

        expect:
        fs.apiRef() == 'work'
        !fs.hasRunBranch()
        new NextflowLakeFSPath(fs, 'a/b').apiRef() == 'work'
    }

    def 'beginning creates a hidden branch from the named one and switches the lakeFS calls to it'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def fs = fileSystem(client)

        when:
        fs.beginRunBranch(SESSION)

        then:
        1 * client.branchExists('repo', RUN) >> false
        1 * client.createHiddenBranch('repo', RUN, 'work')
        fs.hasRunBranch()
        fs.apiRef() == RUN

        and: 'what the pipeline sees does not change'
        def path = new NextflowLakeFSPath(fs, 'a/b.txt')
        path.ref() == 'work'
        path.apiRef() == RUN
        path.toUri().toString() == 'lakefs://repo/work/a/b.txt'
        path.toUriString() == 'lakefs://repo/work/a/b.txt'
    }

    def 'a run branch that exists (a resumed run) is used as it is'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def fs = fileSystem(client)

        when:
        fs.beginRunBranch(SESSION)

        then:
        1 * client.branchExists('repo', RUN) >> true
        0 * client.createHiddenBranch(*_)
        fs.apiRef() == RUN
    }

    def 'beginning twice does it once'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def fs = fileSystem(client)

        when:
        fs.beginRunBranch(SESSION)
        fs.beginRunBranch(SESSION)

        then:
        1 * client.branchExists('repo', RUN) >> false
        1 * client.createHiddenBranch('repo', RUN, 'work')
    }

    def 'another run creating the same branch at the same moment is not an error'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def fs = fileSystem(client)

        when:
        fs.beginRunBranch(SESSION)

        then:
        1 * client.branchExists('repo', RUN) >> false
        1 * client.createHiddenBranch('repo', RUN, 'work') >> { throw new ApiException(409, 'branch already exists') }
        fs.apiRef() == RUN
    }

    def 'finishing commits the run branch, merges it into the named branch and deletes it'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def fs = fileSystem(client)
        client.branchExists('repo', RUN) >> true
        fs.beginRunBranch(SESSION)

        when:
        def result = fs.commitRunBranch('my message')

        then:
        1 * client.commit('repo', RUN, 'my message') >> 'commit-1'
        then:
        1 * client.merge('repo', RUN, 'work', 'my message') >> 'merge-1'
        then:
        1 * client.deleteBranch('repo', RUN)
        result == 'merge-1'
        !fs.hasRunBranch()
        fs.apiRef() == 'work'
    }

    def 'a run that wrote nothing is not an error: nothing to commit or merge, the branch is deleted'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def fs = fileSystem(client)
        client.branchExists('repo', RUN) >> true
        fs.beginRunBranch(SESSION)

        when:
        def result = fs.commitRunBranch('my message')

        then:
        1 * client.commit('repo', RUN, 'my message') >> { throw new ApiException(400, 'Bad Request', [:], '{"message":"commit: no changes"}') }
        1 * client.merge('repo', RUN, 'work', 'my message') >> { throw new ApiException(400, 'Bad Request', [:], '{"message":"no changes"}') }
        1 * client.deleteBranch('repo', RUN)
        result == null
        !fs.hasRunBranch()
    }

    def 'a resumed run whose commit was done before still merges'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def fs = fileSystem(client)
        client.branchExists('repo', RUN) >> true
        fs.beginRunBranch(SESSION)

        when:
        def result = fs.commitRunBranch('my message')

        then:
        1 * client.commit('repo', RUN, 'my message') >> { throw new ApiException(400, 'Bad Request', [:], '{"message":"commit: no changes"}') }
        1 * client.merge('repo', RUN, 'work', 'my message') >> 'merge-2'
        1 * client.deleteBranch('repo', RUN)
        result == 'merge-2'
    }

    def 'a merge that fails is retried'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def fs = fileSystem(client)
        fs.mergeRetryDelayMillis = 1
        client.branchExists('repo', RUN) >> true
        fs.beginRunBranch(SESSION)
        int calls = 0

        when:
        def result = fs.commitRunBranch('my message')

        then:
        1 * client.commit('repo', RUN, 'my message') >> 'commit-1'
        3 * client.merge('repo', RUN, 'work', 'my message') >> {
            if (++calls < 3) throw new ApiException(500, 'predicate failed')
            return 'merge-3'
        }
        1 * client.deleteBranch('repo', RUN)
        result == 'merge-3'
    }

    def 'a merge that keeps failing leaves the run branch in place and fails'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def fs = fileSystem(client)
        fs.mergeRetryDelayMillis = 1
        client.branchExists('repo', RUN) >> true
        fs.beginRunBranch(SESSION)

        when:
        fs.commitRunBranch('my message')

        then:
        1 * client.commit('repo', RUN, 'my message') >> 'commit-1'
        (2.._) * client.merge('repo', RUN, 'work', 'my message') >> { throw new ApiException(409, 'Conflict', [:], '{"message":"conflict found"}') }
        0 * client.deleteBranch(*_)
        def e = thrown(IOException)
        e.message.contains(RUN)
        e.message.contains('work')
        fs.hasRunBranch()
    }

    // ---- a run branch that could not be merged is made visible ----
    // The run branch is hidden (it would clutter the list of branches while runs are going), which also makes
    // it hard to find when it is the only copy of the work of a run. lakeFS cannot change the flag of an
    // existing branch, so a visible branch is created at the same commit; the hidden one stays, so that a
    // resumed run still finds it by name.

    private static final String FAILED = RUN + '-failed'

    def 'a merge that keeps failing creates a visible branch at the run branch, and names it in the error'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def fs = fileSystem(client)
        fs.mergeRetryDelayMillis = 1
        client.branchExists('repo', RUN) >> true
        client.branchExists('repo', FAILED) >> false
        fs.beginRunBranch(SESSION)

        when:
        fs.commitRunBranch('my message')

        then:
        1 * client.commit('repo', RUN, 'my message') >> 'commit-1'
        (2.._) * client.merge('repo', RUN, 'work', 'my message') >> { throw new ApiException(400, 'Bad Request', [:], '{"message":"uncommitted changes (dirty branch)"}') }
        1 * client.createBranch('repo', FAILED, RUN)
        0 * client.deleteBranch(*_)
        def e = thrown(IOException)
        e.message.contains(FAILED)
        e.message.contains(RUN)
        fs.hasRunBranch()
        fs.apiRef() == RUN
    }

    def 'a commit that fails also makes the run branch visible'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def fs = fileSystem(client)
        client.branchExists('repo', RUN) >> true
        client.branchExists('repo', FAILED) >> false
        fs.beginRunBranch(SESSION)

        when:
        fs.commitRunBranch('my message')

        then:
        1 * client.commit('repo', RUN, 'my message') >> { throw new ApiException(500, 'boom') }
        1 * client.createBranch('repo', FAILED, RUN)
        0 * client.merge(*_)
        thrown(ApiException)
    }

    def 'when the visible branch cannot be created the original error is still the one reported'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def fs = fileSystem(client)
        fs.mergeRetryDelayMillis = 1
        client.branchExists('repo', RUN) >> true
        client.branchExists('repo', FAILED) >> false
        fs.beginRunBranch(SESSION)

        when:
        fs.commitRunBranch('my message')

        then:
        1 * client.commit('repo', RUN, 'my message') >> 'commit-1'
        (2.._) * client.merge(*_) >> { throw new ApiException(409, 'Conflict', [:], '{"message":"conflict found"}') }
        1 * client.createBranch('repo', FAILED, RUN) >> { throw new ApiException(500, 'cannot create') }
        def e = thrown(IOException)
        e.message.contains('Cannot merge')
        e.message.contains(RUN)
        !e.message.contains(FAILED)
    }

    def 'a visible branch that already exists (an earlier failure of the same run) is left as it is'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def fs = fileSystem(client)
        fs.mergeRetryDelayMillis = 1
        client.branchExists('repo', RUN) >> true
        client.branchExists('repo', FAILED) >> true
        fs.beginRunBranch(SESSION)

        when:
        fs.commitRunBranch('my message')

        then:
        1 * client.commit('repo', RUN, 'my message') >> 'commit-1'
        (2.._) * client.merge(*_) >> { throw new ApiException(409, 'Conflict', [:], '{"message":"conflict found"}') }
        0 * client.createBranch(*_)
        thrown(IOException)
    }

    def 'a run that merges after an earlier failure removes the visible branch'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def fs = fileSystem(client)
        client.branchExists('repo', RUN) >> true
        client.branchExists('repo', FAILED) >> true
        fs.beginRunBranch(SESSION)

        when:
        def result = fs.commitRunBranch('my message')

        then:
        1 * client.commit('repo', RUN, 'my message') >> 'commit-1'
        1 * client.merge('repo', RUN, 'work', 'my message') >> 'merge-1'
        1 * client.deleteBranch('repo', RUN)
        1 * client.deleteBranch('repo', FAILED)
        result == 'merge-1'
    }

    def 'a successful run has no visible branch to remove'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def fs = fileSystem(client)
        client.branchExists('repo', RUN) >> true
        client.branchExists('repo', FAILED) >> false
        fs.beginRunBranch(SESSION)

        when:
        fs.commitRunBranch('my message')

        then:
        1 * client.commit('repo', RUN, 'my message') >> 'commit-1'
        1 * client.merge('repo', RUN, 'work', 'my message') >> 'merge-1'
        1 * client.deleteBranch('repo', RUN)
        0 * client.deleteBranch('repo', FAILED)
    }

    def 'a commit that fails for another reason fails, nothing is merged or deleted'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def fs = fileSystem(client)
        client.branchExists('repo', RUN) >> true
        fs.beginRunBranch(SESSION)

        when:
        fs.commitRunBranch('my message')

        then:
        1 * client.commit('repo', RUN, 'my message') >> { throw new ApiException(500, 'boom') }
        0 * client.merge(*_)
        0 * client.deleteBranch(*_)
        thrown(ApiException)
        fs.hasRunBranch()
    }

    // ---- a failed run that wrote nothing does not leave its run branch behind ----

    def 'a run branch with nothing of its own is deleted when the run failed'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def fs = fileSystem(client)
        client.branchExists('repo', RUN) >> true
        fs.beginRunBranch(SESSION)

        when:
        def deleted = fs.discardRunBranchIfEmpty()

        then:
        1 * client.hasUncommittedChanges('repo', RUN) >> false
        1 * client.hasChangesSince('repo', 'work', RUN) >> false
        1 * client.deleteBranch('repo', RUN)
        deleted
        !fs.hasRunBranch()
        fs.apiRef() == 'work'
    }

    def 'a run branch with uncommitted work is kept'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def fs = fileSystem(client)
        client.branchExists('repo', RUN) >> true
        fs.beginRunBranch(SESSION)

        when:
        def deleted = fs.discardRunBranchIfEmpty()

        then:
        1 * client.hasUncommittedChanges('repo', RUN) >> true
        0 * client.deleteBranch(*_)
        !deleted
        fs.hasRunBranch()
    }

    def 'a run branch with commits of its own (an earlier attempt) is kept'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def fs = fileSystem(client)
        client.branchExists('repo', RUN) >> true
        fs.beginRunBranch(SESSION)

        when:
        def deleted = fs.discardRunBranchIfEmpty()

        then:
        1 * client.hasUncommittedChanges('repo', RUN) >> false
        1 * client.hasChangesSince('repo', 'work', RUN) >> true
        0 * client.deleteBranch(*_)
        !deleted
        fs.hasRunBranch()
    }

    def 'a run branch is kept when it cannot be checked'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def fs = fileSystem(client)
        client.branchExists('repo', RUN) >> true
        fs.beginRunBranch(SESSION)

        when:
        def deleted = fs.discardRunBranchIfEmpty()

        then:
        1 * client.hasUncommittedChanges('repo', RUN) >> { throw new ApiException(500, 'boom') }
        0 * client.deleteBranch(*_)
        !deleted
        fs.hasRunBranch()
        noExceptionThrown()
    }

    def 'without a run branch there is nothing to discard'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def fs = fileSystem(client)

        expect:
        !fs.discardRunBranchIfEmpty()
    }

    // ---- the provider sends its lakeFS calls to the run branch ----

    private ObjectStats stats(String path) {
        new ObjectStats().path(path).pathType(ObjectStats.PathTypeEnum.OBJECT).sizeBytes(3L).checksum('abc').mtime(1L)
                .physicalAddress('gs://repo-bucket/ns/data/x')
    }

    def 'reads, listings, deletes and existence checks go to the run branch'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def fs = fileSystem(client)
        client.branchExists('repo', RUN) >> true
        fs.beginRunBranch(SESSION)
        def provider = fs.provider()
        def path = new NextflowLakeFSPath(fs, 'a/b.txt')

        when:
        provider.readAttributes(path, java.nio.file.attribute.BasicFileAttributes)
        provider.delete(path)
        provider.exists(path)

        then:
        (1.._) * client.getPathStats('repo', RUN, 'a/b.txt', *_) >> stats('a/b.txt')
        1 * client.deleteObject('repo', RUN, 'a/b.txt')
        0 * client.getPathStats('repo', 'work', *_)
        0 * client.deleteObject('repo', 'work', _)
        0 * client.headObject('repo', 'work', _)
    }

    def 'a copy between two branches with run branches copies between the run branches'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = provider(client)
        def workFs = new NextflowLakeFSFileSystem(provider, URI.create('lakefs://repo/work'), 'repo', 'work')
        def outFs = new NextflowLakeFSFileSystem(provider, URI.create('lakefs://repo/out'), 'repo', 'out')
        client.branchExists('repo', _) >> true
        workFs.beginRunBranch(SESSION)
        outFs.beginRunBranch(SESSION)
        def source = new NextflowLakeFSPath(workFs, 'w/x.txt')
        def target = new NextflowLakeFSPath(outFs, 'published/x.txt')

        when:
        provider.copy(source, target)

        then:
        _ * client.getRepositoryStorageNamespace('repo') >> 'gs://repo-bucket/ns'
        _ * client.getPathStats('repo', RUN, 'w/x.txt', *_) >> stats('w/x.txt')
        1 * client.copyObject('repo', RUN, 'w/x.txt', 'nf-' + SESSION + '-out', 'published/x.txt')
    }

    def 'two paths of the same named branch are the same file, with or without a run branch'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def fs = fileSystem(client)
        client.branchExists('repo', RUN) >> true
        def before = new NextflowLakeFSPath(fs, 'a/b.txt')
        fs.beginRunBranch(SESSION)
        def after = new NextflowLakeFSPath(fs, 'a/b.txt')

        expect:
        before == after
        before.hashCode() == after.hashCode()
        fs.provider().isSameFile(before, after)
    }

    // ---- lakefsCommit() / LakeFSCommitSupport ----

    def 'committing a path whose branch has a run branch finishes the run branch'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def fs = fileSystem(client)
        client.branchExists('repo', RUN) >> true
        fs.beginRunBranch(SESSION)

        when:
        def result = LakeFSCommitSupport.commit(new NextflowLakeFSPath(fs, 'x'), 'msg')

        then:
        1 * client.commit('repo', RUN, 'msg') >> 'c'
        1 * client.merge('repo', RUN, 'work', 'msg') >> 'm'
        1 * client.deleteBranch('repo', RUN)
        0 * client.commit('repo', 'work', _)
        result == 'm'
    }
}
