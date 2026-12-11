package nextflow.lakefs

import spock.lang.Specification

/**
 * Nextflow builds its list of serializers once, from the plugins started at that moment, and numbers the classes
 * in that order. The backend plugin used by physical_path transfers (nf-google, nf-amazon) used to start at the
 * first transfer: in one run before that moment, in the next one after it, and a task saved in the cache by one
 * run could not be read by the next. It now starts with the lakeFS file system.
 */
class LakeFSBackendPluginSpec extends Specification {

    private NextflowLakeFSFileSystemProvider provider(LakeFSSDKClient client, List<String> started, String mode) {
        def provider = new NextflowLakeFSFileSystemProvider()
        provider.lakeFSClient = client
        provider.transferMode = NextflowLakeFSFileSystemProvider.TransferMode.fromString(mode, NextflowLakeFSFileSystemProvider.TransferMode.signedURL)
        provider.pluginStarter = { String id -> started << id }
        return provider
    }

    def 'physical_path on #namespace starts #plugin'() {
        given:
        def client = Mock(LakeFSSDKClient)
        List<String> started = []
        def provider = provider(client, started, 'physical_path')

        when:
        provider.startBackendPlugin('repo')

        then:
        1 * client.getRepositoryStorageNamespace('repo') >> namespace
        started == (plugin ? [plugin] : [])

        where:
        namespace                    | plugin
        'gs://bucket/prefix'         | 'nf-google'
        'GS://bucket/prefix'         | 'nf-google'
        's3://bucket/prefix'         | 'nf-amazon'
        'azure://account/container'  | null
        'local://data'               | null
    }

    def 'signed_url transfers need no backend plugin'() {
        given:
        def client = Mock(LakeFSSDKClient)
        List<String> started = []

        when:
        provider(client, started, 'signed_url').startBackendPlugin('repo')

        then:
        0 * client.getRepositoryStorageNamespace(_)
        started.isEmpty()
    }

    def 'a failure to look up the repository does not stop the file system'() {
        given:
        def client = Mock(LakeFSSDKClient)
        List<String> started = []

        when:
        provider(client, started, 'physical_path').startBackendPlugin('repo')

        then:
        1 * client.getRepositoryStorageNamespace('repo') >> { throw new RuntimeException('unreachable') }
        noExceptionThrown()
        started.isEmpty()
    }
}
