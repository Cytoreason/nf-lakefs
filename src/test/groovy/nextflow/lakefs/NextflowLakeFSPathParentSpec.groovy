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

    // ---- subpath()/getName() are relative; resolve() appends them (Nextflow's PublishOp.getTaskDir) ----
    // Nextflow derives a task dir as base.resolve(file.subpath(base.nameCount, base.nameCount + 2)). isAbsolute()
    // was always true, so resolve() returned the bare subpath ("97/0f45...") without the base, and the later
    // taskDir.relativize(file) failed with "Cannot relativize paths that don't have hierarchical relationship".

    def 'the task dir derived the way Nextflow does keeps the bucket dir prefix'() {
        given:
        def base = p('e2-nextflow-link-test')
        def file = p('e2-nextflow-link-test/97/0f45817bae/sample_loading/part-0/x.parquet')
        def len = base.nameCount

        when:
        def taskDir = base.resolve(file.subpath(len, len + 2)) as NextflowLakeFSPath

        then:
        file.startsWith(base)
        taskDir.objectPath == 'e2-nextflow-link-test/97/0f45817bae'
        taskDir.relativize(file).toString() == 'sample_loading/part-0/x.parquet'
    }

    def 'subpath and getName are relative, full paths are absolute'() {
        given:
        def file = p('a/b/c/d.txt')

        expect:
        file.isAbsolute()
        !file.subpath(0, 2).isAbsolute()
        !file.getName(1).isAbsolute()
        (file.subpath(1, 3) as NextflowLakeFSPath).objectPath == 'b/c'
    }

    def 'resolving a full lakefs path still returns that path'() {
        expect:
        (p('base').resolve(p('x/y')) as NextflowLakeFSPath).objectPath == 'x/y'
    }

    def 'relativize is a relative path and resolving it on another base keeps that base'() {
        given: 'what PublishOp does: targetDir.resolve(sourceTaskDir.relativize(file).toString())'
        def taskDir = p('work/97/0f45')
        def file = p('work/97/0f45/sample_loading/part-0/x.parquet')
        def targetDir = p('notebook_test/disease=uc')

        when:
        def rel = taskDir.relativize(file).toString()

        then:
        rel == 'sample_loading/part-0/x.parquet'
        (targetDir.resolve(rel) as NextflowLakeFSPath).objectPath == 'notebook_test/disease=uc/sample_loading/part-0/x.parquet'
    }

    def 'relativize rejects a sibling that only shares a name prefix'() {
        when:
        p('work/97/0f45').relativize(p('work/97/0f456/x.txt'))

        then:
        thrown(IllegalArgumentException)
    }
}
