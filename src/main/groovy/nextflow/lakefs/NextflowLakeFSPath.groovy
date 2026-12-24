package nextflow.lakefs

import com.google.common.base.Preconditions
import groovy.transform.CompileStatic
import nextflow.file.TagAwareFile

import java.nio.file.FileSystem
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.WatchEvent
import java.nio.file.WatchKey
import java.nio.file.WatchService

/**
 * LakeFS path implementation
 */
@CompileStatic
class NextflowLakeFSPath implements Path, TagAwareFile {
    final NextflowLakeFSFileSystem lakeFSFileSystem
    final String objectPath
    Map<String, String> tags
    String contentType

    NextflowLakeFSFileSystemProvider.LakeFSFileAttributes cachedAttributes

    /**
     * True for the pieces returned by subpath()/getName(int). Every other path is a full repository path (always
     * absolute here); without this flag resolve() could not tell "97/0f45" (a piece to append) from a full path.
     */
    final boolean relative

    NextflowLakeFSPath(NextflowLakeFSFileSystem lakeFSFileSystem, String objectPath) {
        this(lakeFSFileSystem, objectPath, false)
    }

    NextflowLakeFSPath(NextflowLakeFSFileSystem lakeFSFileSystem, String objectPath, boolean relative) {
        this.relative = relative
        this.lakeFSFileSystem = lakeFSFileSystem
        def normalized = objectPath
                .replaceAll(/\/+/, "/")   // collapse multiple slashes
                .replaceFirst(/^\/+/, "") // remove leading slash(s)
        this.objectPath = normalized
    }

    String repository() {
        lakeFSFileSystem.repository
    }

    String ref() {
        lakeFSFileSystem.ref
    }

    /** The branch the lakeFS calls for this path go to: the run branch when there is one, else {@link #ref()}. */
    String apiRef() {
        lakeFSFileSystem.apiRef()
    }

    @Override
    FileSystem getFileSystem() {
        return lakeFSFileSystem
    }

    @Override
    boolean isAbsolute() {
        return !relative
    }

    @Override
    Path getRoot() {
        return new NextflowLakeFSPath(lakeFSFileSystem, "")
    }

    @Override
    Path getFileName() {
//        Preconditions.checkArgument(objectPath == null, "file name " + ref + " " + objectPath)
        if (objectPath.isEmpty()) {
            return new NextflowLakeFSPath(lakeFSFileSystem, "")
        }
        def trimmedObjectPath = objectPath
        if (objectPath.endsWith("/")) { //directory
            trimmedObjectPath = objectPath.substring(0, objectPath.length() - 1)
        }
        final lastSlash = trimmedObjectPath.lastIndexOf('/')
        if (lastSlash == -1) {
            return Paths.get(trimmedObjectPath)
        } else {
            return Paths.get(trimmedObjectPath.substring(lastSlash + 1))
//            return new LakeFSPath(fileSystem, "", objectPath.substring(lastSlash + 1))
        }
    }

    @Override
    Path getParent() {
        if (objectPath.isEmpty()) {
            return null
        }

        // The parent keeps its trailing slash: it is a directory, and in lakeFS "foo" (an object) and "foo/" (a
        // directory) can both exist, so the slash is what tells them apart.
        // But the path we start from may itself end with a slash ("a/b/"): strip it before going up, otherwise
        // the parent of "a/b/" is "a/b/" again and every further .parent returns the same directory
        // (pipelines deriving metadata from f.parent.parent.name got the wrong segment).
        final trimmed = objectPath.endsWith('/') ? objectPath.substring(0, objectPath.length() - 1) : objectPath
        final lastSlash = trimmed.lastIndexOf('/')
        if (lastSlash == -1) {
            return new NextflowLakeFSPath(lakeFSFileSystem, "")
        } else {
            return new NextflowLakeFSPath(lakeFSFileSystem, trimmed.substring(0, lastSlash + 1))
        }
    }

    @Override
    int getNameCount() {
        if (objectPath.isEmpty()) {
            return 0
        }

        // Same segmentation as getName()/subpath(): a trailing slash (a directory marker) is not a name.
        // Counting it made every directory one level deeper than its files, so Nextflow's directory walk
        // (FileHelper.visitFiles compares nameCount to the glob depth) skipped whole subtrees.
        return objectPath.split("/").length
    }

    @Override
    Path getName(int index) {
        if (index < 0) {
            throw new IllegalArgumentException("Index must be non-negative")
        }

        if (objectPath.isEmpty()) {
            throw new IllegalArgumentException("Path has no elements")
        }

        String[] parts = objectPath.split("/")
        if (index >= parts.length) {
            throw new IllegalArgumentException("Index " + index + " is out of bounds")
        }

        return new NextflowLakeFSPath(lakeFSFileSystem, parts[index], true)
    }

    @Override
    Path subpath(int beginIndex, int endIndex) {
        if (beginIndex < 0) {
            throw new IllegalArgumentException("Begin index must be non-negative")
        }

        if (endIndex <= beginIndex) {
            throw new IllegalArgumentException("End index must be greater than begin index")
        }

        String[] parts = objectPath.split("/")
        if (endIndex > parts.length) {
            throw new IllegalArgumentException("End index is out of bounds")
        }

        StringBuilder subpath = new StringBuilder()
        for (int i = beginIndex; i < endIndex; i++) {
            if (i > beginIndex) {
                subpath.append('/')
            }
            subpath.append(parts[i])
        }

        return new NextflowLakeFSPath(lakeFSFileSystem, subpath.toString(), true)
    }

    @Override
    boolean startsWith(Path other) {
        if (!(other instanceof NextflowLakeFSPath)) {
            return false
        }

        NextflowLakeFSPath otherPath = (NextflowLakeFSPath) other
        if (lakeFSFileSystem != otherPath.getFileSystem()) {
            return false
        }

        if (ref() != otherPath.ref()) {
            return false
        }

        return objectPath.startsWith(otherPath.objectPath)
    }

    @Override
    boolean startsWith(String other) {
        return startsWith(new NextflowLakeFSPath(lakeFSFileSystem, other))
    }

    @Override
    boolean endsWith(Path other) {
        if (!(other instanceof NextflowLakeFSPath)) {
            return false
        }

        NextflowLakeFSPath otherPath = (NextflowLakeFSPath) other

        // If other path is absolute, all components must match
        if (otherPath.isAbsolute()) {
            return equals(otherPath)
        }

        // Otherwise, check if this path ends with the other path's components
        String[] thisParts = objectPath.split("/")
        String[] otherParts = otherPath.objectPath.split("/")

        if (otherParts.length > thisParts.length) {
            return false
        }

        for (int i = 0; i < otherParts.length; i++) {
            int thisIndex = thisParts.length - otherParts.length + i
            if (thisParts[thisIndex] != otherParts[i]) {
                return false
            }
        }

        return true
    }

    @Override
    boolean endsWith(String other) {
        return endsWith(new NextflowLakeFSPath(lakeFSFileSystem, other))
    }

    @Override
    Path normalize() {
        def normalizedPath = Path.of(objectPath).normalize().toString()
        // Path is already normalized
        return new NextflowLakeFSPath(lakeFSFileSystem, normalizedPath)
    }


    @Override
    Path resolve(Path other) {
        Preconditions.checkArgument(other instanceof NextflowLakeFSPath, "other must be an instance of %s", NextflowLakeFSPath.class.getName())
        if (other.isAbsolute()) {
            return other
        }

        if (!(other instanceof NextflowLakeFSPath)) {
            throw new IllegalArgumentException("Cannot resolve path of different type")
        }

        NextflowLakeFSPath otherPath = (NextflowLakeFSPath) other

        if (otherPath.ref() && otherPath.ref() != ref()) {
            // If the other path has a different reference, use it fully
            return otherPath
        }

        if (otherPath.objectPath.isEmpty()) {
            return this
        }

        String newPath = objectPath.isEmpty() ? otherPath.objectPath :
                objectPath.endsWith('/') ? objectPath + otherPath.objectPath :
                        objectPath + '/' + otherPath.objectPath

        return child(newPath)
    }

    @Override
    Path resolve(String other) {
        if (other.isEmpty()) {
            return this
        }

        if (other.startsWith('/')) {
            // Absolute path within same ref
            return new NextflowLakeFSPath(lakeFSFileSystem, other.substring(1))
        }

        String newPath = objectPath.isEmpty() ? other :
                objectPath.endsWith('/') ? objectPath + other :
                        objectPath + '/' + other

        return child(newPath)
    }

    /**
     * A path under this one inherits the transfer tag: Nextflow tags only the directory it publishes, and copies a
     * lakeFS directory by resolving each file under it.
     */
    private NextflowLakeFSPath child(String newPath) {
        final result = new NextflowLakeFSPath(lakeFSFileSystem, newPath)
        final transfer = NextflowLakeFSFileSystemProvider.transferTag(tags)
        if (transfer != null)
            result.tags = [(NextflowLakeFSFileSystemProvider.TRANSFER_TAG): transfer]
        return result
    }

    @Override
    Path resolveSibling(Path other) {
        Preconditions.checkArgument(other instanceof NextflowLakeFSPath, "other must be an instance of %s", NextflowLakeFSPath.class.getName())
        Path parent = getParent()
        return parent == null ? other : parent.resolve(other)
    }

    @Override
    Path resolveSibling(String other) {
        Path parent = getParent()
        return parent == null ? new NextflowLakeFSPath(lakeFSFileSystem, other) : parent.resolve(other)
    }

    @Override
    Path relativize(Path other) {
        if (!(other instanceof NextflowLakeFSPath)) {
            throw new IllegalArgumentException("Cannot relativize path of different type")
        }

        NextflowLakeFSPath otherPath = (NextflowLakeFSPath) other

        if (otherPath.fileSystem != lakeFSFileSystem || otherPath.ref() != ref()) {
            throw new IllegalArgumentException("Cannot relativize path with different file system or reference")
        }

        if (objectPath == otherPath.objectPath) {
            return new NextflowLakeFSPath(lakeFSFileSystem, "")
        }

        if (objectPath.isEmpty()) {
            return new NextflowLakeFSPath(lakeFSFileSystem, otherPath.objectPath)
        }

        // "a/b" is a parent of "a/b/c" but not of "a/bc/d"
        if (!otherPath.objectPath.startsWith(objectPath) ||
                !(objectPath.endsWith('/') || otherPath.objectPath.startsWith(objectPath + '/'))) {
            throw new IllegalArgumentException("Cannot relativize paths that don't have hierarchical relationship ${otherPath.objectPath} ${objectPath}")
        }

        // A relative path never starts with a slash. A leading one made targetDir.resolve(relative) mean
        // "absolute within the ref" and drop the whole target prefix (Nextflow's PublishOp does exactly that).
        String relativePath = otherPath.objectPath.substring(objectPath.length()).replaceFirst(/^\/+/, '')
        return Paths.get(relativePath)
    }

    @Override
    URI toUri() {
        // The multi-argument URI constructor quotes only what is illegal in a path (space, '%', ...) and leaves
        // '=', '+', ',' etc. alone, so the result parses back to the same key (see NextflowLakeFSPathFactory.create).
        // URLEncoder is a form encoder (space -> '+', '=' -> '%3D') and did not round trip.
        return new URI(fileSystem.provider().getScheme(), repository(), "/${ref()}/${objectPath ?: ''}".toString(), null, null)
    }

    @Override
    Path toAbsolutePath() {
        return this
    }

    @Override
    Path toRealPath(LinkOption... options) {
        return this
    }

    @Override
    File toFile() {
        throw new UnsupportedOperationException("toFile not supported by lakeFS provider")
    }

    @Override
    WatchKey register(WatchService watcher, WatchEvent.Kind<?>[] events, WatchEvent.Modifier... modifiers) throws IOException {
        return null
    }

    @Override
    Iterator<Path> iterator() {
        List<Path> paths = []

        if (ref()) {
            paths.add(new NextflowLakeFSPath(lakeFSFileSystem, ""))
        }

        if (objectPath) {
            String[] parts = objectPath.split('/')
            StringBuilder currentPath = new StringBuilder()

            for (String part : parts) {
                if (currentPath.length() > 0) {
                    currentPath.append('/')
                }
                currentPath.append(part)
                paths.add(new NextflowLakeFSPath(lakeFSFileSystem, currentPath.toString()))
            }
        }

        return paths.iterator()
    }

    @Override
    int compareTo(Path other) {
        if (!(other instanceof NextflowLakeFSPath)) {
            throw new ClassCastException("Cannot compare different path types")
        }

        NextflowLakeFSPath otherPath = (NextflowLakeFSPath) other

        int cmp = repository() <=> otherPath.repository()
        if (cmp != 0) return cmp

        cmp = ref() <=> otherPath.ref()
        if (cmp != 0) return cmp

        return objectPath <=> otherPath.objectPath
    }

    @Override
    String toString() {
//        if (objectPath.isEmpty()) {
//            return "/"
//        } else {
            return "${objectPath}"
//        }
    }

    @Override
    boolean equals(Object obj) {
        if (!(obj instanceof NextflowLakeFSPath)) {
            return false
        }

        NextflowLakeFSPath other = (NextflowLakeFSPath) obj
        return repository() == other.repository() &&
                ref() == other.ref() &&
                objectPath == other.objectPath
    }

    @Override
    int hashCode() {
        return Objects.hash(repository(), ref(), objectPath)
    }

    @Override
    void setTags(Map<String, String> tags) {
        // checked here and not at the transfer: Nextflow sets the tags before it, outside failOnError,
        // so a wrong value stops the run like a wrong publish mode does
        final transfer = NextflowLakeFSFileSystemProvider.transferTag(tags)
        if (transfer != null && !(transfer in ['link', 'copy']))
            throw new IllegalArgumentException("Invalid value '$transfer' for the '${NextflowLakeFSFileSystemProvider.TRANSFER_TAG}' tag of ${toUriString()}: use 'link' or 'copy'")
        this.tags = tags
    }

    @Override
    void setContentType(String type) {
        this.contentType = type
    }

    @Override
    void setStorageClass(String storageClass) {
        throw new UnsupportedOperationException()
    }
}
