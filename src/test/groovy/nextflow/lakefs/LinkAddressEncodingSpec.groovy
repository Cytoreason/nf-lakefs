package nextflow.lakefs

import com.google.cloud.storage.BlobId
import com.google.cloud.storage.BlobInfo
import com.google.cloud.storage.contrib.nio.CloudStorageConfiguration
import com.google.cloud.storage.contrib.nio.CloudStorageFileSystem
import com.google.cloud.storage.contrib.nio.testing.LocalStorageHelper
import io.lakefs.clients.sdk.model.StagingMetadata
import nextflow.file.FileHelper
import spock.lang.Specification
import spock.lang.Unroll

/** lakeFS takes a physical address literally, so it must hold the object name as it is in storage. */
class LinkAddressEncodingSpec extends Specification {

    @Unroll
    def 'the address linked for "#name" is the object name, not percent-encoded'() {
        given:
        def storage = LocalStorageHelper.getOptions().service
        storage.create(BlobInfo.newBuilder(BlobId.of('ext', name)).build(), 'abc'.bytes)
        def gs = CloudStorageFileSystem.forBucket('ext', CloudStorageConfiguration.DEFAULT, storage.options)
        def client = Mock(LakeFSSDKClient)
        def provider = new NextflowLakeFSFileSystemProvider()
        provider.lakeFSClient = client
        provider.transferMode = NextflowLakeFSFileSystemProvider.TransferMode.physicalPath
        def fs = new NextflowLakeFSFileSystem(provider, URI.create('lakefs://repo/main'), 'repo', 'main')
        def target = new NextflowLakeFSPath(fs, 'out/result.parquet')
        String linked = null

        when:
        try { provider.createLink(target, gs.getPath(name)) }
        catch (Throwable ignored) { /* the fake storage has no crc32c; the address is what is under test */ }

        then:
        _ * client.getRepositoryStorageNamespace('repo') >> 'gs://repo-bucket/ns'
        _ * client.linkPhysicalAddress(*_) >> { args -> linked = args.find { it instanceof StagingMetadata }.staging.physicalAddress; null }
        linked == "gs://ext/$name".toString()

        where:
        name << ['wf/plain.parquet',
                 'wf/disease=ulcerative colitis/result.parquet',
                 'wf/a%20b #1?/é.parquet']
    }
}
