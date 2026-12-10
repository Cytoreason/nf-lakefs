package nextflow.lakefs


import groovy.transform.CompileStatic
import nextflow.file.FileHelper

import java.nio.file.FileStore
import java.nio.file.FileSystem
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.PathMatcher
import java.nio.file.WatchService
import java.nio.file.attribute.UserPrincipalLookupService

/**
 * LakeFS file system implementation
 */
@CompileStatic
class NextflowLakeFSFileSystem extends FileSystem {
    private final NextflowLakeFSFileSystemProvider provider
    private final URI uri
    final String repository
    final String ref
    private final NextflowLakeFSPath rootDirectory

    NextflowLakeFSFileSystem(NextflowLakeFSFileSystemProvider provider, URI uri, String repository, String ref) {
        this.provider = provider
        this.uri = uri
        this.repository = repository
        this.rootDirectory = new NextflowLakeFSPath(this, "")
        this.ref = ref
    }

    @Override
    NextflowLakeFSFileSystemProvider provider() {
        return provider
    }

    @Override
    void close() {
        // Nothing to close
    }

    @Override
    boolean isOpen() {
        return true
    }

    @Override
    boolean isReadOnly() {
        return false
    }

    @Override
    String getSeparator() {
        return "/"
    }

    @Override
    Iterable<Path> getRootDirectories() {
        return [rootDirectory] as Iterable<Path>
    }

    @Override
    Iterable<FileStore> getFileStores() {
        return []
    }

    @Override
    Set<String> supportedFileAttributeViews() {
        return ["basic"] as Set
    }

    @Override
    Path getPath(String first, String... more) {
        String path = first.startsWith("/") ? first.substring(1) : first
        if (more) {
            for (String segment : more) {
                if (segment) {
                    path += "/" + segment
                }
            }
        }

        if (!path) {
            return rootDirectory
        }

        return new NextflowLakeFSPath(this, path)
    }

    /**
     * Nextflow collects glob outputs by matching {@code folder.relativize(file)} against the glob. For a
     * folder whose object path has no trailing slash (every task work directory, as they are built with
     * resolve()), {@link NextflowLakeFSPath#relativize} returns a leading-slash path ("/disease=x/y.parquet"),
     * which a relative glob never matches. Match on the path without that leading slash.
     */
    @Override
    PathMatcher getPathMatcher(String syntaxAndPattern) {
        final PathMatcher delegate = FileHelper.getDefaultPathMatcher(syntaxAndPattern)
        return new PathMatcher() {
            @Override
            boolean matches(Path path) {
                final String text = path.toString()
                return delegate.matches(text.startsWith('/') ? Paths.get(text.replaceFirst(/^\/+/, '')) : path)
            }
        }
    }

    @Override
    UserPrincipalLookupService getUserPrincipalLookupService() {
        throw new UnsupportedOperationException("User principal lookup not supported")
    }

    @Override
    WatchService newWatchService() {
        throw new UnsupportedOperationException("Watch service not supported")
    }
}