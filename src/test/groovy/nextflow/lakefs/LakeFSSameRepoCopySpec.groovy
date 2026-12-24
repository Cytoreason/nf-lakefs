package nextflow.lakefs

import io.lakefs.clients.sdk.ApiClient
import io.lakefs.clients.sdk.BranchesApi
import io.lakefs.clients.sdk.StagingApi
import io.lakefs.clients.sdk.model.StagingLocation
import io.lakefs.clients.sdk.model.StagingMetadata
import io.lakefs.clients.sdk.ObjectsApi
import io.lakefs.clients.sdk.model.BranchCreation
import nextflow.Global
import nextflow.Session
import spock.lang.Requires
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Timeout

import java.nio.file.Files

import static org.junit.Assume.assumeTrue

/**
 * Live check (needs a lakeFS server, same env as LakeFSNioSpec): a copy between two refs of one repository
 * must go through lakeFS's copy api. Linking the source's physical address is rejected with
 * "address is not signed" because the address is inside the repository's own storage namespace.
 */
@Timeout(120)
@Requires({
    System.getenv('LAKEFS_ACCESS_KEY')
            && System.getenv('LAKEFS_SECRET_KEY')
            && System.getenv('LAKEFS_API_URL')
            && System.getenv('LAKEFS_TEST_REPO')
            && System.getenv('LAKEFS_TEST_BRANCH')
})
class LakeFSSameRepoCopySpec extends Specification implements LakeFSBaseSpec {

    static final String REPO = System.getenv('LAKEFS_TEST_REPO')
    static final String BASE_BRANCH = System.getenv('LAKEFS_TEST_BRANCH')

    @Shared ObjectsApi objectsApi
    @Shared BranchesApi branchesApi
    @Shared StagingApi stagingApi
    @Shared String srcBranch = 'tmp-copy-src-' + System.currentTimeMillis()
    @Shared String dstBranch = 'tmp-copy-dst-' + System.currentTimeMillis()

    ObjectsApi getLakeFSClient() { objectsApi }

    def setupSpec() {
        def apiClient = new ApiClient()
        apiClient.setBasePath(System.getenv('LAKEFS_API_URL'))
        apiClient.setUsername(System.getenv('LAKEFS_ACCESS_KEY'))
        apiClient.setPassword(System.getenv('LAKEFS_SECRET_KEY'))
        objectsApi = new ObjectsApi(apiClient)
        branchesApi = new BranchesApi(apiClient)
        stagingApi = new StagingApi(apiClient)
        [srcBranch, dstBranch].each {
            branchesApi.createBranch(REPO, new BranchCreation().name(it).source(BASE_BRANCH)).execute()
        }
    }

    def cleanupSpec() {
        [srcBranch, dstBranch].each {
            try { branchesApi.deleteBranch(REPO, it).execute() } catch (Throwable ignored) { }
        }
    }

    private void configure() {
        def config = [lakefs: [accessKey: System.getenv('LAKEFS_ACCESS_KEY'), secretKey: System.getenv('LAKEFS_SECRET_KEY'),
                               apiUrl: System.getenv('LAKEFS_API_URL'), transferMode: System.getenv('LAKEFS_TRANSFER_MODE') ?: 'signed_url']]
        Global.config = config
        Global.session = Mock(Session) { getConfig() >> config }
    }

    private String physicalAddressOf(String branch, String objectPath) {
        objectsApi.statObject(REPO, branch, objectPath).execute().physicalAddress
    }

    def 'Files.copy between two branches of the same repository copies the object'() {
        given:
        configure()
        def source = lakeFSpath("lakefs://${REPO}/${srcBranch}/copy-test/disease=uc/src.txt")
        def target = lakeFSpath("lakefs://${REPO}/${dstBranch}/published/disease=uc/dst.txt")
        Files.write(source, 'same repo copy\n'.bytes)

        when:
        Files.copy(source, target)

        then:
        existsPath(REPO, dstBranch, 'published/disease=uc/dst.txt')
        readObject(target) == 'same repo copy\n'
    }

    def 'createLink of a file stored in the repository itself is made with the copy API'() {
        given:
        configure()
        def source = lakeFSpath("lakefs://${REPO}/${srcBranch}/copy-test/own/src.txt")
        def target = lakeFSpath("lakefs://${REPO}/${dstBranch}/published/own/dst.txt")
        Files.write(source, 'own file\n'.bytes)

        when:
        Files.createLink(target, source)

        then:
        readObject(target) == 'own file\n'
    }

    def 'a linked source is copied by Files.copy and linked by createLink'() {
        given: 'an object on the base branch whose data lives outside the repository (linked from the executor bucket)'
        configure()
        def external = null
        def after = ''
        for (int page = 0; page < 60 && external == null; page++) {
            def list = objectsApi.listObjects(REPO, BASE_BRANCH).prefix('e2-nextflow-link-test/').amount(1000).after(after).execute()
            external = list.results.find { it.pathType.value == 'object' && it.physicalAddress.startsWith('gs://cyto_cc/') }
            if (!list.pagination.hasMore) break
            after = list.pagination.nextOffset
        }
        assumeTrue('no object linked from gs://cyto_cc on the test branch to use as a source', external != null)

        and: 'the same kind of link, in the source branch'
        stagingApi.linkPhysicalAddress(REPO, srcBranch, 'copy-test/linked.parquet', new StagingMetadata()
                .staging(new StagingLocation().physicalAddress(external.physicalAddress))
                .checksum(external.checksum).sizeBytes(external.sizeBytes)).execute()
        def source = lakeFSpath("lakefs://${REPO}/${srcBranch}/copy-test/linked.parquet")
        def target = lakeFSpath("lakefs://${REPO}/${dstBranch}/published/linked.parquet")
        def copied = lakeFSpath("lakefs://${REPO}/${dstBranch}/published/copied.parquet")

        when:
        Files.createLink(target, source)
        Files.copy(source, copied)

        then: 'the link references the same data, the copy does not'
        physicalAddressOf(dstBranch, 'published/linked.parquet') == external.physicalAddress
        physicalAddressOf(dstBranch, 'published/copied.parquet') != external.physicalAddress
    }
}
