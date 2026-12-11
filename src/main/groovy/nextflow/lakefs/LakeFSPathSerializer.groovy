package nextflow.lakefs

import com.esotericsoftware.kryo.Kryo
import com.esotericsoftware.kryo.Serializer
import com.esotericsoftware.kryo.io.Input
import com.esotericsoftware.kryo.io.Output
import groovy.transform.CompileStatic
import nextflow.util.SerializerRegistrant

/**
 * Kryo serializer for lakeFS paths. Nextflow serializes the context of an `exec:` task (its inputs included) to
 * cache it; without this it serialized the fields of the path, down to the lakeFS HTTP client, failed, and the
 * task was never cached.
 *
 * Writes the repository, the branch (or ref) the pipeline named, the object path and whether the path is
 * relative. Reads them back into a path of the file system of that repository and branch, so a run branch of
 * that file system applies to it too.
 */
@CompileStatic
class LakeFSPathSerializer extends Serializer<NextflowLakeFSPath> implements SerializerRegistrant {

    @Override
    void register(Map<Class, Object> serializers) {
        serializers.put(NextflowLakeFSPath, LakeFSPathSerializer)
    }

    @Override
    void write(Kryo kryo, Output output, NextflowLakeFSPath path) {
        output.writeString(path.repository())
        output.writeString(path.ref())
        output.writeString(path.objectPath ?: '')
        output.writeBoolean(!path.isAbsolute())
    }

    @Override
    NextflowLakeFSPath read(Kryo kryo, Input input, Class<NextflowLakeFSPath> type) {
        final String repository = input.readString()
        final String ref = input.readString()
        final String objectPath = input.readString()
        final boolean relative = input.readBoolean()
        final root = NextflowLakeFSPathFactory.create("lakefs://${repository}/${ref}/".toString())
        return new NextflowLakeFSPath((NextflowLakeFSFileSystem) root.getFileSystem(), objectPath, relative)
    }
}
