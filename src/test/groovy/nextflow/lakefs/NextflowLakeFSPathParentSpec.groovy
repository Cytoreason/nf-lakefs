package nextflow.lakefs

import spock.lang.Shared
import spock.lang.Specification

/**
 * getParent() must go up exactly one level each time. The parent keeps a trailing slash (it is a directory; in
 * lakeFS "foo" and "foo/" can both exist), but the parent of "a/b/" used to be "a/b/" again, so every .parent after the first returned the same directory
 * (E2: f.parent.parent.parent.parent.name of .../<dataset>/meta_pca_projection/pc_n=1/part-0/x.parquet was 'part-0').
 */
class NextflowLakeFSPathParentSpec extends Specification {

    @Shared NextflowLakeFSFileSystem fs = new NextflowLakeFSFileSystem(
            new NextflowLakeFSFileSystemProvider(), URI.create('lakefs://repo/branch'), 'repo', 'branch')

    private NextflowLakeFSPath p(String objectPath) { new NextflowLakeFSPath(fs, objectPath) }

    def 'the parent chain goes up one level at a time'() {
        given:
        def f = p('work/ab/GSE1__GPL1/meta_pca_projection/pc_n=1/part-0/sample_loadings.parquet')

        expect:
        f.parent.name == 'part-0'
        f.parent.parent.name == 'pc_n=1'
        f.parent.parent.parent.name == 'meta_pca_projection'
        f.parent.parent.parent.parent.name == 'GSE1__GPL1'
        f.parent.parent.parent.parent.parent.name == 'ab'
    }

    def 'parent of #PATH is #PARENT'() {
        expect:
        (p(PATH).parent as NextflowLakeFSPath)?.objectPath == PARENT

        where:
        PATH                | PARENT
        'a/b/c.txt'         | 'a/b/'
        'a/b/c/'            | 'a/b/'    // a directory marker: its parent is the directory above, not itself
        'a/b'               | 'a/'
        'a'                 | ''
    }

    def 'the root has no parent'() {
        expect:
        p('').parent == null
    }

    def 'resolveSibling still works on the parent'() {
        expect:
        (p('a/b/c.txt').resolveSibling('d.txt') as NextflowLakeFSPath).objectPath == 'a/b/d.txt'
    }
}
