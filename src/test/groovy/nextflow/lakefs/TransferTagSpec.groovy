package nextflow.lakefs

import io.lakefs.clients.sdk.model.ObjectStats
import spock.lang.Specification

import java.nio.file.FileSystem
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.spi.FileSystemProvider

/** The lakefs.transfer publish tag: an explicit choice between linking and copying. */
class TransferTagSpec extends Specification {

    static final String NAMESPACE = 'gs://repo-bucket/lakefs/ns'
    static final String LINKED = 'gs://cyto_cc/wf-1/out.parquet'

    private NextflowLakeFSFileSystemProvider providerWith(LakeFSSDKClient client) {
        def provider = new NextflowLakeFSFileSystemProvider()
        provider.lakeFSClient = client
        provider.transferMode = NextflowLakeFSFileSystemProvider.TransferMode.physicalPath
        return provider
    }

    private NextflowLakeFSPath path(NextflowLakeFSFileSystemProvider provider, String objectPath, Map tags = null) {
        def fs = new NextflowLakeFSFileSystem(provider, URI.create('lakefs://repo/main'), 'repo', 'main')
        def result = new NextflowLakeFSPath(fs, objectPath)
        result.setTags(tags)
        return result
    }

    private static ObjectStats linkedStats() {
        new ObjectStats().path('a/out.parquet').pathType(ObjectStats.PathTypeEnum.OBJECT).sizeBytes(3L)
                .checksum('abc').physicalAddress(LINKED)
    }

    private Path gsFile() {
        def gs = Stub(FileSystemProvider) { getScheme() >> 'gs' }
        def fs = Stub(FileSystem) { provider() >> gs }
        return Stub(Path) {
            getFileSystem() >> fs
            toUri() >> URI.create('gs://cyto_cc/wf-1/out.parquet')
            toString() >> '/wf-1/out.parquet'
        }
    }

    def 'tag copy makes a real copy of a lakeFS source that is a link'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerWith(client)

        when:
        provider.copy(path(provider, 'a/out.parquet'), path(provider, 'b/out.parquet', ['lakefs.transfer': 'copy']))

        then:
        _ * client.getRepositoryStorageNamespace('repo') >> NAMESPACE
        _ * client.getPathStats(*_) >> linkedStats()
        0 * client.linkPhysicalAddress(*_)
        1 * client.copyObject('repo', 'main', 'a/out.parquet', 'main', 'b/out.parquet')
    }

    def 'tag #tag on a gs source: staged copy = #staged'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerWith(client)

        when:
        try { provider.upload(gsFile(), path(provider, 'b/out.parquet', tag ? ['lakefs.transfer': tag] : null)) }
        catch (Throwable ignored) { /* neither the link nor the staged copy has a live backend */ }

        then:
        _ * client.getRepositoryStorageNamespace('repo') >> NAMESPACE
        (staged ? 1 : 0) * client.getStagingLocation(*_)

        where:
        tag    | staged
        null   | true
        'link' | false
        'copy' | true
    }

    def 'an unknown tag value fails as soon as Nextflow sets it, before any transfer, like a wrong publish mode'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def target = path(providerWith(client), 'b/out.parquet')

        when:
        target.setTags(['lakefs.transfer': 'lnik'])

        then:
        def e = thrown(IllegalArgumentException)
        e.message.contains('lnik')
        e.message.contains('lakefs://repo/main/b/out.parquet')
        0 * client._
    }

    def 'tag link together with copyNoFollow fails'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerWith(client)

        when:
        provider.copy(path(provider, 'a/out.parquet'), path(provider, 'b/out.parquet', ['lakefs.transfer': 'link']),
                LinkOption.NOFOLLOW_LINKS)

        then:
        _ * client.getRepositoryStorageNamespace('repo') >> NAMESPACE
        _ * client.getPathStats(*_) >> linkedStats()
        def e = thrown(IllegalArgumentException)
        e.message.contains('copyNoFollow')
        0 * client.linkPhysicalAddress(*_)
    }

    def 'the transfer tag is not saved as object metadata, other tags are'() {
        given:
        def client = Mock(LakeFSSDKClient)
        def provider = providerWith(client)
        def target = path(provider, 'b/out.parquet', ['lakefs.transfer': 'link', team: 'x'])

        when:
        provider.copy(path(provider, 'a/out.parquet'), target)

        then:
        _ * client.getRepositoryStorageNamespace('repo') >> NAMESPACE
        _ * client.getPathStats(*_) >> linkedStats()
        1 * client.linkPhysicalAddress('repo', 'main', 'b/out.parquet', { it.userMetadata == [team: 'x'] })
    }

    def 'every file of a tagged directory output gets the transfer tag'() {
        given:
        def dir = Files.createTempDirectory('transfer')
        Files.createDirectories(dir.resolve('sub'))
        def file = Files.write(dir.resolve('sub/a.txt'), 'abc'.bytes)
        def provider = Spy(NextflowLakeFSFileSystemProvider)
        def target = path(provider, 'b/dir', ['lakefs.transfer': 'link'])
        List<NextflowLakeFSPath> children = []

        when:
        provider.upload(dir, target)

        then:
        1 * provider.upload(file, _, _) >> { args -> children << args[1] }
        children*.objectPath == ['b/dir/sub/a.txt']
        children*.tags == [['lakefs.transfer': 'link']]

        cleanup:
        dir.toFile().deleteDir()
    }

    def 'paths under a tagged directory keep the transfer tag, which Nextflow relies on to copy a lakeFS directory'() {
        given:
        def provider = providerWith(Mock(LakeFSSDKClient))
        def dir = path(provider, 'b/dir', ['lakefs.transfer': 'link', team: 'x'])

        expect:
        ((NextflowLakeFSPath) dir.resolve('sub/a.txt')).tags == ['lakefs.transfer': 'link']
        ((NextflowLakeFSPath) path(provider, 'b/dir').resolve('a.txt')).tags == null
    }
}
