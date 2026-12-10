package nextflow.lakefs

import nextflow.file.FileHelper
import spock.lang.Specification
import spock.lang.Unroll

/**
 * Nextflow collects glob outputs by matching {@code folder.relativize(file)} against the glob
 * (FileHelper.visitFiles). A work directory built with resolve() has no trailing slash, so
 * relativize() yields a leading-slash path; the glob must still match (issue #50).
 */
class NextflowLakeFSPathMatcherSpec extends Specification {

    // one file system for the whole spec: relativize() rejects paths from different file systems
    private final NextflowLakeFSFileSystem fs = new NextflowLakeFSFileSystem(
            new NextflowLakeFSFileSystemProvider(), URI.create('lakefs://repo/branch'), 'repo', 'branch')

    private NextflowLakeFSPath path(String objectPath) {
        return new NextflowLakeFSPath(fs, objectPath)
    }

    @Unroll
    def 'glob #GLOB matches #FILE under a work directory without a trailing slash: #EXPECTED'() {
        given:
        def folder = path('work/ab/cdef')
        def file = path("work/ab/cdef/${FILE}")
        def matcher = FileHelper.getPathMatcherFor("glob:${GLOB}", folder.fileSystem)

        expect:
        matcher.matches(folder.relativize(file)) == EXPECTED

        where:
        GLOB                       | FILE                                                                                     | EXPECTED
        'disease=*/**/*.parquet'   | 'disease=ulcerative colitis/tissue=colon/signature_id=gut_v9/evidence_cell_signature.parquet' | true
        'collection=*/e.parquet'   | 'collection=btm/e.parquet'                                                               | true
        '*.parquet'                | 'a.parquet'                                                                              | true
        'out_*.txt'                | 'out_1.txt'                                                                              | true
        'disease=*/**/*.parquet'   | 'other/tissue=colon/e.parquet'                                                           | false
        '*.parquet'                | 'sub/a.parquet'                                                                          | false
        'collection=*/e.parquet'   | 'collection=btm/x.csv'                                                                   | false
    }
}
