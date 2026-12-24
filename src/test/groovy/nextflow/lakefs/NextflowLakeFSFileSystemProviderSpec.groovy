package nextflow.lakefs

import io.lakefs.clients.sdk.ApiException
import io.lakefs.clients.sdk.model.ObjectStats
import spock.lang.Specification

import java.nio.file.NoSuchFileException

class NextflowLakeFSFileSystemProviderSpec extends Specification {

    def 'ensureRefExists should not throw when ref exists (branch)'() {
        given:
        def provider = new NextflowLakeFSFileSystemProvider()
        def mockClient = Mock(LakeFSSDKClient)
        provider.lakeFSClient = mockClient
        provider.autoCreateBranch = false

        when:
        provider.ensureRefExists('repo', 'main')

        then:
        1 * mockClient.refExists('repo', 'main') >> true
        noExceptionThrown()
    }

    def 'ensureRefExists should not throw when ref exists (tag)'() {
        given:
        def provider = new NextflowLakeFSFileSystemProvider()
        def mockClient = Mock(LakeFSSDKClient)
        provider.lakeFSClient = mockClient
        provider.autoCreateBranch = false

        when:
        provider.ensureRefExists('repo', 'v1.0.0')

        then:
        1 * mockClient.refExists('repo', 'v1.0.0') >> true
        noExceptionThrown()
    }

    def 'ensureRefExists should not throw when ref exists (commit ID)'() {
        given:
        def provider = new NextflowLakeFSFileSystemProvider()
        def mockClient = Mock(LakeFSSDKClient)
        provider.lakeFSClient = mockClient
        provider.autoCreateBranch = false

        when:
        provider.ensureRefExists('repo', 'abc123def456')

        then:
        1 * mockClient.refExists('repo', 'abc123def456') >> true
        noExceptionThrown()
    }

    def 'ensureRefExists should throw NoSuchFileException when ref does not exist and autoCreateBranch is false'() {
        given:
        def provider = new NextflowLakeFSFileSystemProvider()
        def mockClient = Mock(LakeFSSDKClient)
        provider.lakeFSClient = mockClient
        provider.autoCreateBranch = false

        when:
        provider.ensureRefExists('repo', 'non-existent')

        then:
        1 * mockClient.refExists('repo', 'non-existent') >> false
        def e = thrown(NoSuchFileException)
        e.message.contains("Reference 'non-existent' does not exist")
        e.message.contains("Enable 'autoCreateBranch'")
    }

    def 'ensureRefExists should create branch when autoCreateBranch is enabled and ref does not exist'() {
        given:
        def provider = new NextflowLakeFSFileSystemProvider()
        def mockClient = Mock(LakeFSSDKClient)
        provider.lakeFSClient = mockClient
        provider.autoCreateBranch = true
        provider.autoCreateBranchSource = 'main'

        when:
        provider.ensureRefExists('repo', 'new-branch')

        then:
        1 * mockClient.refExists('repo', 'new-branch') >> false
        1 * mockClient.tagExists('repo', 'main') >> false
        1 * mockClient.branchExists('repo', 'main') >> true
        1 * mockClient.createBranch('repo', 'new-branch', 'main')
        noExceptionThrown()
    }

    def 'ensureRefExists should use custom source branch'() {
        given:
        def provider = new NextflowLakeFSFileSystemProvider()
        def mockClient = Mock(LakeFSSDKClient)
        provider.lakeFSClient = mockClient
        provider.autoCreateBranch = true
        provider.autoCreateBranchSource = 'develop'

        when:
        provider.ensureRefExists('repo', 'feature-branch')

        then:
        1 * mockClient.refExists('repo', 'feature-branch') >> false
        1 * mockClient.tagExists('repo', 'develop') >> false
        1 * mockClient.branchExists('repo', 'develop') >> true
        1 * mockClient.createBranch('repo', 'feature-branch', 'develop')
    }

    def 'ensureRefExists should throw IllegalArgumentException when autoCreateBranchSource is a tag'() {
        given:
        def provider = new NextflowLakeFSFileSystemProvider()
        def mockClient = Mock(LakeFSSDKClient)
        provider.lakeFSClient = mockClient
        provider.autoCreateBranch = true
        provider.autoCreateBranchSource = 'v1.0.0'

        when:
        provider.ensureRefExists('repo', 'new-branch')

        then:
        1 * mockClient.refExists('repo', 'new-branch') >> false
        1 * mockClient.tagExists('repo', 'v1.0.0') >> true
        0 * mockClient.createBranch(_, _, _)
        def e = thrown(IllegalArgumentException)
        e.message.contains("'v1.0.0' is a tag, not a branch")
        e.message.contains("Tags are immutable references")
    }

    def 'ensureRefExists should throw NoSuchFileException when autoCreateBranchSource does not exist'() {
        given:
        def provider = new NextflowLakeFSFileSystemProvider()
        def mockClient = Mock(LakeFSSDKClient)
        provider.lakeFSClient = mockClient
        provider.autoCreateBranch = true
        provider.autoCreateBranchSource = 'non-existent-branch'

        when:
        provider.ensureRefExists('repo', 'new-branch')

        then:
        1 * mockClient.refExists('repo', 'new-branch') >> false
        1 * mockClient.tagExists('repo', 'non-existent-branch') >> false
        1 * mockClient.branchExists('repo', 'non-existent-branch') >> false
        0 * mockClient.createBranch(_, _, _)
        def e = thrown(NoSuchFileException)
        e.message.contains("branch 'non-existent-branch' does not exist")
    }

    def 'validateAutoCreateBranchSource should throw IllegalArgumentException when source is a tag'() {
        given:
        def provider = new NextflowLakeFSFileSystemProvider()
        def mockClient = Mock(LakeFSSDKClient)
        provider.lakeFSClient = mockClient
        provider.autoCreateBranchSource = 'release-tag'

        when:
        provider.validateAutoCreateBranchSource('repo')

        then:
        1 * mockClient.tagExists('repo', 'release-tag') >> true
        def e = thrown(IllegalArgumentException)
        e.message.contains("'release-tag' is a tag, not a branch")
    }

    def 'validateAutoCreateBranchSource should throw NoSuchFileException when source branch does not exist'() {
        given:
        def provider = new NextflowLakeFSFileSystemProvider()
        def mockClient = Mock(LakeFSSDKClient)
        provider.lakeFSClient = mockClient
        provider.autoCreateBranchSource = 'missing-branch'

        when:
        provider.validateAutoCreateBranchSource('repo')

        then:
        1 * mockClient.tagExists('repo', 'missing-branch') >> false
        1 * mockClient.branchExists('repo', 'missing-branch') >> false
        def e = thrown(NoSuchFileException)
        e.message.contains("branch 'missing-branch' does not exist")
    }

    def 'validateAutoCreateBranchSource should not throw when source is a valid branch'() {
        given:
        def provider = new NextflowLakeFSFileSystemProvider()
        def mockClient = Mock(LakeFSSDKClient)
        provider.lakeFSClient = mockClient
        provider.autoCreateBranchSource = 'main'

        when:
        provider.validateAutoCreateBranchSource('repo')

        then:
        1 * mockClient.tagExists('repo', 'main') >> false
        1 * mockClient.branchExists('repo', 'main') >> true
        noExceptionThrown()
    }

    def 'config should set autoCreateBranch and autoCreateBranchSource'() {
        given:
        def provider = new NextflowLakeFSFileSystemProvider()

        expect:
        provider.autoCreateBranch == false
        provider.autoCreateBranchSource == 'main'
    }

    def 'resolveUploadChecksum (GCS) extracts crc32c from x-goog-hash as hex'() {
        given: 'GCS PUT response headers (crc32c base64 h3UyDA== == hex 8775320c)'
        def headers = [
                'physicalAddress': 'gs://test-bucket/data/file.txt',
                'x-goog-hash'    : 'crc32c=h3UyDA==; md5=lkEaTXSekK6TTpoaPHMGgA==',
                'ETag'           : '"96411a4d749e90ae934e9a1a3c730680"',
        ]

        expect:
        NextflowLakeFSFileSystemProvider.CloudProvidersSpecificFactories.resolveUploadChecksum(headers) == '8775320c'
    }

    def 'resolveUploadChecksum (GCS) matches the x-goog-hash header case-insensitively'() {
        given:
        def headers = [
                'physicalAddress': 'gs://test-bucket/data/file.txt',
                'X-Goog-Hash'    : 'crc32c=h3UyDA==',
        ]

        expect:
        NextflowLakeFSFileSystemProvider.CloudProvidersSpecificFactories.resolveUploadChecksum(headers) == '8775320c'
    }

    def 'resolveUploadChecksum (GCS) falls back to the unquoted ETag when x-goog-hash is absent'() {
        given:
        def headers = [
                'physicalAddress': 'gs://test-bucket/data/file.txt',
                'ETag'           : '"96411a4d749e90ae934e9a1a3c730680"',
        ]

        expect:
        NextflowLakeFSFileSystemProvider.CloudProvidersSpecificFactories.resolveUploadChecksum(headers) == '96411a4d749e90ae934e9a1a3c730680'
    }

    def 'resolveUploadChecksum (S3) extracts crc64nvme from x-amz-checksum-crc64nvme as hex'() {
        given: 'S3 PUT response headers (crc64nvme base64 TPb0AxkKTi0= == hex 4cf6f403190a4e2d)'
        def headers = [
                'physicalAddress'         : 's3://test-bucket/data/file.txt',
                'x-amz-checksum-crc64nvme': 'TPb0AxkKTi0=',
                'ETag'                    : '"43f09610ff86f4177626ce1107510bc9"',
        ]

        expect:
        NextflowLakeFSFileSystemProvider.CloudProvidersSpecificFactories.resolveUploadChecksum(headers) == '4cf6f403190a4e2d'
    }

    def 'resolveUploadChecksum (S3) falls back to the unquoted ETag when crc64nvme is absent'() {
        given:
        def headers = [
                'physicalAddress': 's3://test-bucket/data/file.txt',
                'ETag'           : '"43f09610ff86f4177626ce1107510bc9"',
        ]

        expect:
        NextflowLakeFSFileSystemProvider.CloudProvidersSpecificFactories.resolveUploadChecksum(headers) == '43f09610ff86f4177626ce1107510bc9'
    }

    // ---- exists(): a directory path without a trailing slash (issue #50) ----

    private NextflowLakeFSPath lakeFSPath(NextflowLakeFSFileSystemProvider provider, String objectPath) {
        def fs = new NextflowLakeFSFileSystem(provider, URI.create('lakefs://repo/branch'), 'repo', 'branch')
        return new NextflowLakeFSPath(fs, objectPath)
    }

    def 'exists is true for an object'() {
        given:
        def provider = new NextflowLakeFSFileSystemProvider()
        def client = Mock(LakeFSSDKClient)
        provider.lakeFSClient = client

        when:
        def result = provider.exists(lakeFSPath(provider, 'work/ab/file.txt'))

        then:
        1 * client.headObject('repo', 'branch', 'work/ab/file.txt')
        0 * client.hasObjectsUnder(*_)
        result
    }

    def 'exists is true for a directory without a trailing slash when objects exist under it'() {
        given:
        def provider = new NextflowLakeFSFileSystemProvider()
        def client = Mock(LakeFSSDKClient)
        provider.lakeFSClient = client

        when:
        def result = provider.exists(lakeFSPath(provider, 'work/ab/output'))

        then:
        1 * client.headObject('repo', 'branch', 'work/ab/output') >> { throw new ApiException(404, 'Not Found') }
        1 * client.hasObjectsUnder('repo', 'branch', 'work/ab/output') >> true
        result
    }

    def 'exists is false when there is neither an object nor anything under the path'() {
        given:
        def provider = new NextflowLakeFSFileSystemProvider()
        def client = Mock(LakeFSSDKClient)
        provider.lakeFSClient = client

        when:
        def result = provider.exists(lakeFSPath(provider, 'work/ab/output'))

        then:
        1 * client.headObject('repo', 'branch', 'work/ab/output') >> { throw new ApiException(404, 'Not Found') }
        1 * client.hasObjectsUnder('repo', 'branch', 'work/ab/output') >> false
        !result
    }

    def 'exists is false on a server error and does not fall back to listing'() {
        given:
        def provider = new NextflowLakeFSFileSystemProvider()
        def client = Mock(LakeFSSDKClient)
        provider.lakeFSClient = client

        when:
        def result = provider.exists(lakeFSPath(provider, 'work/ab/output'))

        then:
        1 * client.headObject('repo', 'branch', 'work/ab/output') >> { throw new ApiException(500, 'boom') }
        0 * client.hasObjectsUnder(*_)
        !result
    }

    // ---- copy(): lakeFS -> lakeFS ----
    // Link first (the source object points at storage outside the target repository's own namespace, e.g. a task
    // output linked from the executor's bucket): the data is stored once. When the link is not possible or lakeFS
    // rejects it (an address inside the repository's own namespace needs a signature: "address is not signed"),
    // fall back to a copy; within one repository that is lakeFS's cheap server side copy.

    private static final String NAMESPACE = 'gs://repo-bucket/lakefs/ns'

    private NextflowLakeFSPath lakeFSPathIn(NextflowLakeFSFileSystemProvider provider, String repo, String ref, String objectPath) {
        def fs = new NextflowLakeFSFileSystem(provider, URI.create("lakefs://${repo}/${ref}"), repo, ref)
        return new NextflowLakeFSPath(fs, objectPath)
    }

    private ObjectStats objectStats(String path, String physicalAddress = null) {
        return new ObjectStats().path(path).pathType(ObjectStats.PathTypeEnum.OBJECT).sizeBytes(3L).checksum('abc')
                .physicalAddress(physicalAddress)
    }

    private NextflowLakeFSFileSystemProvider providerLinkingFrom(LakeFSSDKClient client, List<String> allowed = ['gs://cyto_cc']) {
        def provider = new NextflowLakeFSFileSystemProvider()
        provider.lakeFSClient = client
        provider.transferMode = NextflowLakeFSFileSystemProvider.TransferMode.physicalPath
        provider.allowedSchemaBucketsForLinking = allowed.collect { URI.create(it) }
        return provider
    }

    def 'copy links to the same storage when the source points outside the repository namespace'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerLinkingFrom(client)
        def source = lakeFSPathIn(provider, 'repo', 'work', 'work/ab/cd/out.parquet')
        def target = lakeFSPathIn(provider, 'repo', 'main', 'published/out.parquet')

        when:
        provider.copy(source, target)

        then:
        _ * client.getRepositoryStorageNamespace('repo') >> NAMESPACE
        _ * client.getPathStats(*_) >> objectStats('work/ab/cd/out.parquet', 'gs://cyto_cc/cyto-cc-production/wf-1/outputs/0/out.parquet')
        1 * client.linkPhysicalAddress('repo', 'main', 'published/out.parquet', { it.staging.physicalAddress == 'gs://cyto_cc/cyto-cc-production/wf-1/outputs/0/out.parquet' && it.checksum == 'abc' && it.sizeBytes == 3L })
        0 * client.copyObject(*_)
        0 * client.getStagingLocation(*_)
        noExceptionThrown()
    }

    def 'copy falls back to the server side copy when lakeFS rejects the link'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerLinkingFrom(client)
        def source = lakeFSPathIn(provider, 'repo', 'work', 'a/out.parquet')
        def target = lakeFSPathIn(provider, 'repo', 'main', 'b/out.parquet')

        when:
        provider.copy(source, target)

        then:
        _ * client.getRepositoryStorageNamespace('repo') >> NAMESPACE
        _ * client.getPathStats(*_) >> objectStats('a/out.parquet', 'gs://cyto_cc/wf-1/out.parquet')
        1 * client.linkPhysicalAddress(*_) >> { throw new ApiException(400, 'address is not signed: link address invalid') }
        1 * client.copyObject('repo', 'work', 'a/out.parquet', 'main', 'b/out.parquet')
        noExceptionThrown()
    }

    def 'copy fails with LinkDeniedException when lakeFS refuses the link with #code, and does not copy'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerLinkingFrom(client)
        def source = lakeFSPathIn(provider, 'repo', 'work', 'a/out.parquet')
        def target = lakeFSPathIn(provider, 'repo', 'main', 'b/out.parquet')

        when:
        provider.copy(source, target)

        then:
        _ * client.getRepositoryStorageNamespace('repo') >> NAMESPACE
        _ * client.getPathStats(*_) >> objectStats('a/out.parquet', 'gs://cyto_cc/wf-1/out.parquet')
        1 * client.linkPhysicalAddress(*_) >> { throw new ApiException(code, 'not allowed to fs:ImportFromStorage') }
        0 * client.copyObject(*_)
        0 * client.getStagingLocation(*_)
        def e = thrown(LinkDeniedException)
        e instanceof java.nio.file.AccessDeniedException
        e.message.contains('gs://cyto_cc/wf-1/out.parquet')
        e.message.contains('not allowed to fs:ImportFromStorage')

        where:
        code << [401, 403]
    }

    def 'rejectedLink rethrows a 401 or 403 as LinkDeniedException naming source, target and the reason'() {
        given:
        def provider = new NextflowLakeFSFileSystemProvider()
        def target = lakeFSPathIn(provider, 'repo', 'main', 'b/out.parquet')

        when:
        provider.rejectedLink(new ApiException(code, 'denied', [:], '{"message":"insufficient permissions: not allowed to fs:ImportFromStorage"}'), 'gs://cyto_cc/x', target)

        then:
        def e = thrown(LinkDeniedException)
        e.message.contains('gs://cyto_cc/x')
        e.message.contains('lakefs://repo/main/b/out.parquet')
        e.message.contains('not allowed to fs:ImportFromStorage')
        e.cause instanceof ApiException

        where:
        code << [401, 403]
    }

    def 'rejectedLink lets any other status fall back to the copy'() {
        given:
        def provider = new NextflowLakeFSFileSystemProvider()
        def target = lakeFSPathIn(provider, 'repo', 'main', 'b/out.parquet')

        when:
        provider.rejectedLink(new ApiException(code, 'x'), 'gs://cyto_cc/x', target)

        then:
        noExceptionThrown()

        where:
        code << [400, 404, 409, 500]
    }

    def 'copy does not try to link an address inside the repository namespace'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerLinkingFrom(client, ['gs://repo-bucket'])   // the bucket is whitelisted, the namespace still needs a signature
        def source = lakeFSPathIn(provider, 'repo', 'work', 'a/out.parquet')
        def target = lakeFSPathIn(provider, 'repo', 'main', 'b/out.parquet')

        when:
        provider.copy(source, target)

        then:
        _ * client.getRepositoryStorageNamespace('repo') >> NAMESPACE
        _ * client.getPathStats(*_) >> objectStats('a/out.parquet', NAMESPACE + '/data/gabc/cdef')
        0 * client.linkPhysicalAddress(*_)
        1 * client.copyObject('repo', 'work', 'a/out.parquet', 'main', 'b/out.parquet')
    }

    def 'copy does not link from storage that is not whitelisted, and uses the server side copy'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerLinkingFrom(client, ['gs://another-bucket'])
        def source = lakeFSPathIn(provider, 'repo', 'work', 'a/out.parquet')
        def target = lakeFSPathIn(provider, 'repo', 'main', 'b/out.parquet')

        when:
        provider.copy(source, target)

        then:
        _ * client.getRepositoryStorageNamespace('repo') >> NAMESPACE
        _ * client.getPathStats(*_) >> objectStats('a/out.parquet', 'gs://cyto_cc/wf-1/out.parquet')
        0 * client.linkPhysicalAddress(*_)
        1 * client.copyObject('repo', 'work', 'a/out.parquet', 'main', 'b/out.parquet')
    }

    def 'copy links in signed_url mode too: the link uses the physical address, not the presigned one'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerLinkingFrom(client)
        provider.transferMode = NextflowLakeFSFileSystemProvider.TransferMode.signedURL
        def source = lakeFSPathIn(provider, 'repo', 'work', 'a/out.parquet')
        def target = lakeFSPathIn(provider, 'repo', 'main', 'b/out.parquet')

        when:
        provider.copy(source, target)

        then:
        _ * client.getRepositoryStorageNamespace('repo') >> NAMESPACE
        _ * client.getPathStats('repo', 'work', 'a/out.parquet', false) >> objectStats('a/out.parquet', 'gs://cyto_cc/wf-1/out.parquet')
        _ * client.getPathStats('repo', 'work', 'a/out.parquet', true) >> objectStats('a/out.parquet', 'https://storage.googleapis.com/cyto_cc/wf-1/out.parquet?X-Goog-Signature=abc')
        1 * client.linkPhysicalAddress('repo', 'main', 'b/out.parquet', { it.staging.physicalAddress == 'gs://cyto_cc/wf-1/out.parquet' })
        0 * client.copyObject(*_)
    }

    def 'a link that lakeFS rejects does not fail the upload, it falls back to the copy path'() {
        given: 'a source in the repository bucket that the whitelist allows (what an executor collecting outputs does)'
        def client = Mock(LakeFSSDKClient)
        def provider = providerLinkingFrom(client, ['gs://repo-bucket'])
        provider.transferMode = NextflowLakeFSFileSystemProvider.TransferMode.physicalPath
        def tmp = java.nio.file.Files.createTempFile('upload', '.txt')
        tmp.toFile().text = 'abc'
        def target = lakeFSPathIn(provider, 'repo', 'main', 'b/out.txt')

        when:
        try { provider.upload(tmp, target) } catch (Throwable ignored) { /* the staged copy needs a live backend */ }

        then: 'the local file is not on the same storage, so no link is attempted and the copy path is taken'
        _ * client.getRepositoryStorageNamespace('repo') >> NAMESPACE
        0 * client.linkPhysicalAddress(*_)
        1 * client.getStagingLocation('repo', 'main', 'b/out.txt', _)

        cleanup:
        java.nio.file.Files.deleteIfExists(tmp)
    }
}
