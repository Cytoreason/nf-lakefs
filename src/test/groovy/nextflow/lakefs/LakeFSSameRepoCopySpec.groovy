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
        [srcBranch, dstBranch].each {
            branchesApi.createBranch(REPO, new BranchCreation().name(it).source(BASE_BRANCH)).execute()
        }
    }

    def cleanupSpec() {
        [srcBranch, dstBranch].each {
            try { branchesApi.deleteBranch(REPO, it).execute() } catch (Throwable ignored) { }
        }
    }

    def 'Files.copy between two branches of the same repository copies the object'() {
        given:
        def config = [lakefs: [accessKey: System.getenv('LAKEFS_ACCESS_KEY'), secretKey: System.getenv('LAKEFS_SECRET_KEY'),
                               apiUrl: System.getenv('LAKEFS_API_URL'), transferMode: System.getenv('LAKEFS_TRANSFER_MODE') ?: 'signed_url']]
        Global.config = config
        Global.session = Mock(Session) { getConfig() >> config }
        def source = lakeFSpath("lakefs://${REPO}/${srcBranch}/copy-test/disease=uc/src.txt")
        def target = lakeFSpath("lakefs://${REPO}/${dstBranch}/published/disease=uc/dst.txt")
        Files.write(source, 'same repo copy\n'.bytes)

        when:
        Files.copy(source, target)

        then:
        existsPath(REPO, dstBranch, 'published/disease=uc/dst.txt')
        readObject(target) == 'same repo copy\n'
    }
}
