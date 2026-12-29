package nextflow.lakefs

import io.lakefs.clients.sdk.model.StagingLocation
import com.sun.net.httpserver.HttpServer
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

    // ---- copy() copies; createLink() and the lakefs.transfer: link tag link or fail ----

    private static final String NAMESPACE = 'gs://repo-bucket/lakefs/ns'

    private NextflowLakeFSPath lakeFSPathIn(NextflowLakeFSFileSystemProvider provider, String repo, String ref, String objectPath) {
        def fs = new NextflowLakeFSFileSystem(provider, URI.create("lakefs://${repo}/${ref}"), repo, ref)
        return new NextflowLakeFSPath(fs, objectPath)
    }

    private ObjectStats objectStats(String path, String physicalAddress = null) {
        return new ObjectStats().path(path).pathType(ObjectStats.PathTypeEnum.OBJECT).sizeBytes(3L).checksum('abc')
                .physicalAddress(physicalAddress)
    }

    private NextflowLakeFSFileSystemProvider providerFor(LakeFSSDKClient client) {
        def provider = new NextflowLakeFSFileSystemProvider()
        provider.lakeFSClient = client
        provider.transferMode = NextflowLakeFSFileSystemProvider.TransferMode.physicalPath
        return provider
    }

    private static final String LINKED = 'gs://cyto_cc/wf-1/out.parquet'

    def 'a plain copy of a linked file makes a real copy'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerFor(client)

        when:
        provider.copy(lakeFSPathIn(provider, 'repo', 'work', 'a/out.parquet'), lakeFSPathIn(provider, 'repo', 'main', 'b/out.parquet'))

        then:
        0 * client.linkPhysicalAddress(*_)
        1 * client.copyObject('repo', 'work', 'a/out.parquet', 'main', 'b/out.parquet')
    }

    def '#how links a file that points at external storage'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerFor(client)
        def source = lakeFSPathIn(provider, 'repo', 'work', 'a/out.parquet')
        def target = lakeFSPathIn(provider, 'other', 'main', 'b/out.parquet')

        when:
        request(provider, source, target)

        then:
        _ * client.getRepositoryStorageNamespace('other') >> NAMESPACE
        _ * client.getPathStats('repo', 'work', 'a/out.parquet', false) >> objectStats('a/out.parquet', LINKED)
        1 * client.linkPhysicalAddress('other', 'main', 'b/out.parquet', { it.staging.physicalAddress == LINKED && it.checksum == 'abc' && it.sizeBytes == 3L })
        0 * client.copyObject(*_)
        0 * client.getStagingLocation(*_)

        where:
        how             | request
        'createLink'    | { p, s, t -> p.createLink(t, s) }
        'the link tag'  | { p, s, t -> t.setTags(['lakefs.transfer': 'link']); p.copy(s, t) }
    }

    def 'a link to a regular file of the same repository uses the lakeFS copy API'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerFor(client)

        when:
        provider.createLink(lakeFSPathIn(provider, 'repo', 'main', 'b/out.parquet'), lakeFSPathIn(provider, 'repo', 'work', 'a/out.parquet'))

        then:
        _ * client.getRepositoryStorageNamespace('repo') >> NAMESPACE
        _ * client.getPathStats(*_) >> objectStats('a/out.parquet', NAMESPACE + '/data/gabc/cdef')
        0 * client.linkPhysicalAddress(*_)
        1 * client.copyObject('repo', 'work', 'a/out.parquet', 'main', 'b/out.parquet')
    }

    def 'a link lakeFS refuses with #code fails with LinkDeniedException and copies nothing'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerFor(client)

        when:
        provider.createLink(lakeFSPathIn(provider, 'repo', 'main', 'b/out.parquet'), lakeFSPathIn(provider, 'repo', 'work', 'a/out.parquet'))

        then:
        _ * client.getRepositoryStorageNamespace('repo') >> NAMESPACE
        _ * client.getPathStats(*_) >> objectStats('a/out.parquet', LINKED)
        1 * client.linkPhysicalAddress(*_) >> { throw new ApiException(code, 'not allowed to fs:ImportFromStorage') }
        0 * client.copyObject(*_)
        def e = thrown(LinkDeniedException)
        e.message.contains(LINKED)
        e.message.contains('not allowed to fs:ImportFromStorage')

        where:
        code << [401, 403]
    }

    def 'a link lakeFS refuses with #code fails with its reason and copies nothing'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerFor(client)
        def target = lakeFSPathIn(provider, 'repo', 'main', 'b/out.parquet')
        target.setTags(['lakefs.transfer': 'link'])

        when:
        provider.copy(lakeFSPathIn(provider, 'repo', 'work', 'a/out.parquet'), target)

        then:
        _ * client.getRepositoryStorageNamespace('repo') >> NAMESPACE
        _ * client.getPathStats(*_) >> objectStats('a/out.parquet', LINKED)
        1 * client.linkPhysicalAddress(*_) >> { throw new ApiException(code, 'some reason') }
        0 * client.copyObject(*_)
        def e = thrown(java.nio.file.FileSystemException)
        !(e instanceof java.nio.file.AccessDeniedException)
        e.message.contains('some reason')

        where:
        code << [400, 409, 500]
    }

    def 'a link to #address cannot be made: it is not the storage type of the repository'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerFor(client)

        when:
        provider.createLink(lakeFSPathIn(provider, 'repo', 'main', 'b/out.parquet'), lakeFSPathIn(provider, 'repo', 'work', 'a/out.parquet'))

        then:
        _ * client.getRepositoryStorageNamespace('repo') >> NAMESPACE
        _ * client.getPathStats(*_) >> objectStats('a/out.parquet', address)
        0 * client.linkPhysicalAddress(*_)
        0 * client.copyObject(*_)
        def e = thrown(UnsupportedOperationException)
        e.message.contains(address)
        e.message.contains('only files already in gs:// storage can be linked')

        where:
        address << ['s3://cyto_cc/x', 'https://storage.googleapis.com/cyto_cc/x']
    }

    def '#how uploads a local file, which cannot be linked'() {
        given:
        def received = new ByteArrayOutputStream()
        def server = HttpServer.create(new InetSocketAddress('127.0.0.1', 0), 0)
        server.createContext('/') { exchange ->
            received << exchange.requestBody
            exchange.responseHeaders.add('x-goog-hash', 'crc32c=AAAAAA==')
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.start()
        def client = Mock(LakeFSSDKClient)
        def provider = providerFor(client)
        provider.transferMode = NextflowLakeFSFileSystemProvider.TransferMode.signedURL
        def staging = new StagingLocation()
                .physicalAddress('gs://repo-bucket/lakefs/ns/data/new')
                .presignedUrl("http://127.0.0.1:${server.address.port}/put".toString())
        def source = java.nio.file.Files.createTempFile('local', '.json')
        source.text = 'local data'
        def target = lakeFSPathIn(provider, 'repo', 'main', 'b/out.json')

        when:
        request(provider, source, target)

        then:
        1 * client.getStagingLocation('repo', 'main', 'b/out.json', true) >> staging
        1 * client.linkPhysicalAddress('repo', 'main', 'b/out.json', {
            it.staging.physicalAddress == 'gs://repo-bucket/lakefs/ns/data/new' && it.sizeBytes == 10L
        })
        received.toString() == 'local data'

        cleanup:
        server?.stop(0)
        java.nio.file.Files.deleteIfExists(source)

        where:
        how            | request
        'createLink'   | { p, s, t -> p.createLink(t, s) }
        'the link tag' | { p, s, t -> t.setTags(['lakefs.transfer': 'link']); p.upload(s, t) }
    }

    def 'createLink of a directory is not supported'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerFor(client)
        def dir = java.nio.file.Files.createTempDirectory('link')

        when:
        provider.createLink(lakeFSPathIn(provider, 'repo', 'main', 'b/dir'), dir)

        then:
        0 * client.linkPhysicalAddress(*_)
        thrown(UnsupportedOperationException)

        cleanup:
        dir.toFile().deleteDir()
    }

    def 'the old bucket list can still be assigned and has no effect'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerFor(client)

        when:
        provider.allowedSchemaBucketsForLinking = [URI.create('gs://another-bucket')]
        provider.createLink(lakeFSPathIn(provider, 'repo', 'main', 'b/out.parquet'), lakeFSPathIn(provider, 'repo', 'work', 'a/out.parquet'))

        then:
        provider.allowedSchemaBucketsForLinking == []
        _ * client.getRepositoryStorageNamespace('repo') >> NAMESPACE
        _ * client.getPathStats(*_) >> objectStats('a/out.parquet', LINKED)
        1 * client.linkPhysicalAddress(*_)
    }

    def 'a new file system has a lakeFS client and checks its ref'() {
        given:
        def checked = []
        def provider = new NextflowLakeFSFileSystemProvider() {
            @Override
            void ensureRefExists(String repository, String ref) { checked << repository + '/' + ref }
            @Override
            protected void startBackendPlugin(String repository) {}
        }

        when:
        provider.newFileSystem(URI.create('lakefs://repo/main/a'), [apiUrl: 'http://localhost:1/api/v1', accessKey: 'a', secretKey: 'b',
                                                                     allowedSchemaBucketsForLinking: ['gs://old-setting']])

        then:
        provider.@lakeFSClient != null
        checked == ['repo/main']
    }
}
