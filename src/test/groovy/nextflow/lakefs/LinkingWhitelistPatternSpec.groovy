package nextflow.lakefs

import spock.lang.Specification
import spock.lang.Unroll

/**
 * Entries of the linking whitelist: {@code scheme://bucket} (exact, as before), a bucket glob
 * ({@code gs://*-public-*}, {@code s3://*}) or {@code *} for any storage.
 */
class LinkingWhitelistPatternSpec extends Specification {

    private static final String NS = 'gs://repo-bucket/lakefs/ns'

    @Unroll
    def 'pattern #pattern vs #source -> #expected'() {
        expect:
        LinkingWhitelist.matches(pattern, URI.create(source)) == expected

        where:
        pattern                  | source                              | expected
        // exact entries: as before
        'gs://cyto_cc'           | 'gs://cyto_cc/a/b.parquet'          | true
        'gs://cyto_cc'           | 'gs://cyto_cc2/a/b.parquet'         | false
        'gs://cyto_cc'           | 's3://cyto_cc/a/b.parquet'          | false
        'gs://cyto_cc/some/path' | 'gs://cyto_cc/other/b.parquet'      | true    // the path of an entry was never used
        'GS://cyto_cc'           | 'gs://cyto_cc/x'                    | true
        // bucket globs
        'gs://*-public-*'        | 'gs://cr-public-data/x'             | true
        'gs://*-public-*'        | 'gs://cr-private-data/x'            | false
        'gs://*-public-*'        | 's3://cr-public-data/x'             | false
        'gs://cyto_cc*'          | 'gs://cyto_cc_public/x'             | true
        'gs://cyto_cc?'          | 'gs://cyto_cc1/x'                   | true
        'gs://cyto_cc?'          | 'gs://cyto_cc12/x'                  | false
        'gs://a.b-*'             | 'gs://a.b-c/x'                      | true
        'gs://a.b-*'             | 'gs://aXb-c/x'                      | false    // '.' is not a wildcard
        // any bucket of a scheme
        's3://*'                 | 's3://anything/x'                   | true
        's3://*'                 | 'gs://anything/x'                   | false
        // everything
        '*'                      | 'gs://anything/x'                   | true
        '*'                      | 's3://anything/x'                   | true
        // no accidental regex
        'gs://x+y'               | 'gs://xxy/x'                        | false
        'gs://x+y'               | 'gs://x+y/x'                        | true
    }

    def 'blank entries match nothing'() {
        expect:
        !LinkingWhitelist.matches('', URI.create('gs://b/x'))
        !LinkingWhitelist.matches(null, URI.create('gs://b/x'))
        !LinkingWhitelist.matches('   ', URI.create('gs://b/x'))
    }

    def 'a bare * is reported as allowing everything'() {
        expect:
        LinkingWhitelist.allowsEverything(['gs://a', ' * '])
        !LinkingWhitelist.allowsEverything(['gs://*', 's3://*'])
        !LinkingWhitelist.allowsEverything([])
    }

    // ---- through the provider ----

    private NextflowLakeFSFileSystemProvider providerWith(List<String> configured, List<String> runtime = []) {
        LakeFSSDKClient.metaClass.refExists = { String repo, String ref -> true }
        def provider = new NextflowLakeFSFileSystemProvider()
        provider.newFileSystem(URI.create('lakefs://repo/main/x'),
                [apiUrl: 'http://localhost:8000/api/v1', accessKey: 'k', secretKey: 's', allowedSchemaBucketsForLinking: configured])
        provider.allowedSchemaBucketsForLinking = runtime.collect { URI.create(it) }
        return provider
    }

    def cleanup() {
        LakeFSSDKClient.metaClass = null
    }

    def 'configured patterns are applied by the link check'() {
        given:
        def provider = providerWith(['gs://*-public-*'])

        expect:
        provider.isSameBackendStorage('gs://cr-public-data/x.parquet', NS)
        !provider.isSameBackendStorage('gs://cr-private-data/x.parquet', NS)
    }

    def 'runtime patterns (a URI assigned to the property) are applied too'() {
        given:
        def provider = providerWith([], ['gs://*-public-*'])

        expect:
        provider.isSameBackendStorage('gs://cr-public-data/x.parquet', NS)
        !provider.isSameBackendStorage('gs://cr-private-data/x.parquet', NS)
    }

    def 'a bare * in the configuration allows any bucket of the repository backend'() {
        given:
        def provider = providerWith(['*'])

        expect:
        provider.isSameBackendStorage('gs://any-bucket/x.parquet', NS)
    }

    def 'a bare * never allows a different backend than the repository one'() {
        given:
        def provider = providerWith(['*'], ['*'])

        expect:
        !provider.isSameBackendStorage('s3://any-bucket/x.parquet', NS)
    }

    def 'without a whitelist only the repository bucket is the same backend'() {
        given:
        def provider = providerWith([])

        expect:
        provider.isSameBackendStorage('gs://repo-bucket/other/x.parquet', NS)
        !provider.isSameBackendStorage('gs://another-bucket/x.parquet', NS)
    }
}
