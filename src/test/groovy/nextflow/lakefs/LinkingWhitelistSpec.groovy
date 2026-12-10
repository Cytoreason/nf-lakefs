package nextflow.lakefs

import spock.lang.Specification

/**
 * The linking whitelist can be set at runtime (the public property, assigned by whoever knows which storage is
 * safe to link from). Creating a file system for another repository/ref used to overwrite it with the list from
 * the configuration, silently turning links into copies for the rest of the run.
 */
class LinkingWhitelistSpec extends Specification {

    def setup() {
        LakeFSSDKClient.metaClass.refExists = { String repo, String ref -> true }
    }

    def cleanup() {
        LakeFSSDKClient.metaClass = null
    }

    private static Map config(List<String> allowed = []) {
        [apiUrl: 'http://localhost:8000/api/v1', accessKey: 'k', secretKey: 's', allowedSchemaBucketsForLinking: allowed]
    }

    private static Set<String> effective(NextflowLakeFSFileSystemProvider provider) {
        provider.effectiveAllowedSchemaBucketsForLinking.collect { it.toString() } as Set
    }

    def 'a whitelist set at runtime survives the creation of another file system'() {
        given:
        def provider = new NextflowLakeFSFileSystemProvider()
        provider.newFileSystem(URI.create('lakefs://repo-a/main/x'), config())
        provider.allowedSchemaBucketsForLinking = [URI.create('gs://cyto_cc'), URI.create('s3://cyto_cc')]

        when: 'the pipeline touches another repository and another ref'
        provider.newFileSystem(URI.create('lakefs://repo-b/main/x'), config())
        provider.newFileSystem(URI.create('lakefs://repo-a/other/x'), config())

        then: 'the property someone assigned is untouched (it used to be overwritten by the config list)'
        provider.allowedSchemaBucketsForLinking*.toString() == ['gs://cyto_cc', 's3://cyto_cc']
        effective(provider) == ['gs://cyto_cc', 's3://cyto_cc'] as Set
    }

    def 'the configured list is applied and combined with the runtime list'() {
        given:
        def provider = new NextflowLakeFSFileSystemProvider()
        provider.newFileSystem(URI.create('lakefs://repo-a/main/x'), config(['gs://configured']))

        expect:
        effective(provider) == ['gs://configured'] as Set

        when:
        provider.allowedSchemaBucketsForLinking = [URI.create('gs://runtime'), URI.create('gs://configured')]
        provider.newFileSystem(URI.create('lakefs://repo-b/main/x'), config(['gs://configured']))

        then: 'both, without duplicates'
        effective(provider) == ['gs://configured', 'gs://runtime'] as Set
        provider.effectiveAllowedSchemaBucketsForLinking.size() == 2
    }

    def 'clearing the runtime list leaves only the configured one'() {
        given:
        def provider = new NextflowLakeFSFileSystemProvider()
        provider.newFileSystem(URI.create('lakefs://repo-a/main/x'), config(['gs://configured']))
        provider.allowedSchemaBucketsForLinking = [URI.create('gs://runtime')]

        when:
        provider.allowedSchemaBucketsForLinking = []

        then:
        effective(provider) == ['gs://configured'] as Set
    }

    def 'nothing configured and nothing set means no whitelist'() {
        given:
        def provider = new NextflowLakeFSFileSystemProvider()
        provider.newFileSystem(URI.create('lakefs://repo-a/main/x'), config())

        expect:
        provider.effectiveAllowedSchemaBucketsForLinking.isEmpty()
    }
}
