package nextflow.lakefs

import com.esotericsoftware.kryo.Kryo
import com.esotericsoftware.kryo.io.Input
import com.esotericsoftware.kryo.io.Output
import nextflow.Global
import nextflow.util.SerializerRegistrant
import spock.lang.Specification

/**
 * Nextflow serializes the context of an `exec:` task (its inputs included) with Kryo to cache it. Without a
 * serializer for lakeFS paths it serialized their fields, down to the lakeFS HTTP client, failed, and the task
 * was never cached ("Resume will not work on this process").
 */
class LakeFSPathSerializerSpec extends Specification {

    def setup() {
        LakeFSSDKClient.metaClass.refExists = { String repo, String ref -> true }
        Global.config = [lakefs: [apiUrl: 'http://localhost:8000/api/v1', accessKey: 'k', secretKey: 's']]
    }

    def cleanup() {
        LakeFSSDKClient.metaClass = null
        Global.config = null
    }

    private static Kryo kryo() {
        def kryo = new Kryo()
        Map<Class, Object> serializers = [:]
        new LakeFSPathSerializer().register(serializers)
        serializers.each { type, serializer -> kryo.register(type, serializer instanceof Class ? (com.esotericsoftware.kryo.Serializer) ((Class) serializer).getDeclaredConstructor().newInstance() : serializer as com.esotericsoftware.kryo.Serializer) }
        return kryo
    }

    private static Object roundTrip(Object value) {
        def kryo = kryo()
        def bytes = new ByteArrayOutputStream()
        def output = new Output(bytes)
        kryo.writeClassAndObject(output, value)
        output.close()
        return kryo.readClassAndObject(new Input(new ByteArrayInputStream(bytes.toByteArray())))
    }

    def 'it is a serializer registrant for lakeFS paths'() {
        given:
        Map<Class, Object> serializers = [:]

        when:
        def registrant = new LakeFSPathSerializer()
        registrant.register(serializers)

        then:
        registrant instanceof SerializerRegistrant
        serializers[NextflowLakeFSPath] == LakeFSPathSerializer
    }

    def 'a path survives a round trip: #objectPath'() {
        given:
        def path = NextflowLakeFSPathFactory.create("lakefs://repo/main/x").fileSystem.getPath(objectPath)

        when:
        def copy = roundTrip(path)

        then:
        copy instanceof NextflowLakeFSPath
        copy == path
        copy.toUri() == path.toUri()
        ((NextflowLakeFSPath) copy).objectPath == ((NextflowLakeFSPath) path).objectPath
        copy.isAbsolute()

        where:
        objectPath << ['work/ab/cdef/out.txt', 'dataset_id=GSE1/file name+%&;.parquet', 'dir/', '']
    }

    def 'the copy belongs to the same file system, so it uses the same run branch'() {
        given:
        def path = NextflowLakeFSPathFactory.create('lakefs://repo/main/work/a.txt')

        when:
        def copy = (NextflowLakeFSPath) roundTrip(path)

        then:
        copy.fileSystem.is(path.fileSystem)
        copy.apiRef() == path.apiRef()
    }

    def 'a relative path stays relative'() {
        given:
        def base = NextflowLakeFSPathFactory.create('lakefs://repo/main/a/b/c.txt')
        def relative = base.subpath(1, 3)

        when:
        def copy = (NextflowLakeFSPath) roundTrip(relative)

        then:
        !copy.isAbsolute()
        copy == relative
        copy.toString() == relative.toString()
    }

    def 'a list of paths (an input of an exec task) survives a round trip'() {
        given:
        def paths = ['lakefs://repo/main/w/1/a.txt', 'lakefs://repo/other/w/2/b.txt'].collect { NextflowLakeFSPathFactory.create(it) }

        when:
        def copy = roundTrip(new ArrayList(paths))

        then:
        copy == paths
    }
}
