package nextflow.lakefs

import io.lakefs.clients.sdk.model.ObjectStats
import io.lakefs.clients.sdk.model.ObjectStatsList
import nextflow.file.FileHelper
import spock.lang.Specification
import spock.lang.Unroll

import java.nio.file.Files
import java.nio.file.NoSuchFileException

/**
 * Collecting task outputs from a lakefs:// work directory, the way Nextflow does it
 * (FileHelper.visitFiles over the task directory), against an in-memory lakeFS that follows
 * lakeFS's listing semantics: prefix + '/' delimiter, and a bare prefix is not an object.
 * Issue #50.
 */
class LakeFSWorkdirGlobSpec extends Specification {

    static final List<String> KEYS = [
            'work/ab/cd/.command.sh',
            'work/ab/cd/output/annotation_types.parquet',
            'work/ab/cd/output/fetch_status.txt',
            'work/ab/cd/output/dataset_id=GSE1/sample_annotations.parquet',
            'work/ab/cd/output/dataset_id=GSE1/accession_map.parquet',
            'work/ab/cd/output/dataset_id=GSE2/sample_annotations.parquet',
            'work/ab/cd/collection=btm/evidence_geneset_genes.parquet',
            'work/ab/cd/collection=h/evidence_geneset_genes.parquet',
            'work/ab/cd/disease=ulcerative colitis/tissue=colon/signature_id=gut_v9/evidence_cell_signature.parquet',
            'work/ab/cd/result.txt',
    ]

    NextflowLakeFSFileSystemProvider provider
    NextflowLakeFSFileSystem fs

    def setup() {
        provider = new NextflowLakeFSFileSystemProvider()
        provider.lakeFSClient = fakeLakeFS(KEYS)
        fs = new NextflowLakeFSFileSystem(provider, URI.create('lakefs://repo/branch'), 'repo', 'branch')
        provider.fileSystems.put(NextflowLakeFSFileSystemProvider.getFileSystemKey('repo', 'branch'), fs)
    }

    private LakeFSSDKClient fakeLakeFS(List<String> keys) {
        def client = Stub(LakeFSSDKClient)
        client.listObjects(_, _, _) >> { String repo, String ref, String prefix ->
            def seen = new LinkedHashSet<String>()
            def list = new ObjectStatsList()
            keys.findAll { it.startsWith(prefix) }.each { String key ->
                int idx = key.indexOf('/', prefix.length())
                if (idx >= 0) {
                    def common = key.substring(0, idx + 1)
                    if (seen.add(common))
                        list.addResultsItem(new ObjectStats().path(common).pathType(ObjectStats.PathTypeEnum.COMMON_PREFIX))
                } else {
                    list.addResultsItem(new ObjectStats().path(key).pathType(ObjectStats.PathTypeEnum.OBJECT).sizeBytes(1L).mtime(0L))
                }
            }
            list
        }
        client.getPathStats(_, _, _) >> { String repo, String ref, String path ->
            if (path in keys)
                return new ObjectStats().path(path).pathType(ObjectStats.PathTypeEnum.OBJECT).sizeBytes(1L).mtime(0L)
            if (path.endsWith('/') || keys.any { it.startsWith(path + '/') })
                return new ObjectStats().path(path).pathType(ObjectStats.PathTypeEnum.COMMON_PREFIX).mtime(0L)
            throw new NoSuchFileException(path)
        }
        return client
    }

    private List<String> collect(String folder, String glob) {
        def found = []
        FileHelper.visitFiles(new NextflowLakeFSPath(fs, folder), glob) { found << it.toString() }
        return found.sort()
    }

    @Unroll
    def 'getNameCount of #PATH is #COUNT'() {
        expect:
        new NextflowLakeFSPath(fs, PATH).nameCount == COUNT

        where:
        PATH         | COUNT
        ''           | 0
        'a'          | 1
        'a/b'        | 2
        'a/b/'       | 2
        'a/b/c/'     | 3
    }

    def 'a directory stream on a path without a trailing slash lists its children, not itself'() {
        when:
        def names = Files.newDirectoryStream(new NextflowLakeFSPath(fs, 'work/ab/cd/output')).collect { it.toString() }

        then:
        names.containsAll(['work/ab/cd/output/annotation_types.parquet',
                           'work/ab/cd/output/fetch_status.txt',
                           'work/ab/cd/output/dataset_id=GSE1/',
                           'work/ab/cd/output/dataset_id=GSE2/'])
        !names.contains('work/ab/cd/output/')
    }

    @Unroll
    def 'collects #GLOB under #FOLDER'() {
        expect:
        collect(FOLDER, GLOB) == EXPECTED

        where:
        FOLDER             | GLOB                                      | EXPECTED
        'work/ab/cd/output' | 'dataset_id=*/sample_annotations.parquet' | ['work/ab/cd/output/dataset_id=GSE1/sample_annotations.parquet',
                                                                          'work/ab/cd/output/dataset_id=GSE2/sample_annotations.parquet']
        'work/ab/cd'        | 'collection=*/evidence_geneset_genes.parquet' | ['work/ab/cd/collection=btm/evidence_geneset_genes.parquet',
                                                                              'work/ab/cd/collection=h/evidence_geneset_genes.parquet']
        'work/ab/cd'        | 'disease=*/**/*.parquet'                  | ['work/ab/cd/disease=ulcerative colitis/tissue=colon/signature_id=gut_v9/evidence_cell_signature.parquet']
        'work/ab/cd'        | '*.txt'                                   | ['work/ab/cd/result.txt']
        'work/ab/cd/output' | '*.parquet'                               | ['work/ab/cd/output/annotation_types.parquet']
    }
}
