package io.github.theuntamed839.datastore4j.crash;

import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.FileSystem;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.WatchService;
import java.nio.file.attribute.UserPrincipalLookupService;
import java.nio.file.spi.FileSystemProvider;
import java.util.Set;
import java.util.stream.StreamSupport;

/** The crashable file system: a view of the underlying JIMFS file system whose operations go through {@link CrashFs}. */
final class CrashFsFileSystem extends FileSystem {
    private final CrashFsProvider provider;
    final FileSystem base;

    CrashFsFileSystem(CrashFsProvider provider, FileSystem base) {
        this.provider = provider;
        this.base = base;
        provider.fileSystem = this;
    }

    CrashFsPath wrap(Path basePath) {
        return new CrashFsPath(this, basePath);
    }

    @Override
    public FileSystemProvider provider() {
        return provider;
    }

    @Override
    public void close() throws IOException {
        base.close();
    }

    @Override
    public boolean isOpen() {
        return base.isOpen();
    }

    @Override
    public boolean isReadOnly() {
        return false;
    }

    @Override
    public String getSeparator() {
        return base.getSeparator();
    }

    @Override
    public Iterable<Path> getRootDirectories() {
        return StreamSupport.stream(base.getRootDirectories().spliterator(), false).map(p -> (Path) wrap(p)).toList();
    }

    @Override
    public Iterable<FileStore> getFileStores() {
        return base.getFileStores();
    }

    @Override
    public Set<String> supportedFileAttributeViews() {
        return base.supportedFileAttributeViews();
    }

    @Override
    public Path getPath(String first, String... more) {
        return wrap(base.getPath(first, more));
    }

    @Override
    public PathMatcher getPathMatcher(String syntaxAndPattern) {
        PathMatcher matcher = base.getPathMatcher(syntaxAndPattern);
        return path -> matcher.matches(CrashFsPath.unwrap(path));
    }

    @Override
    public UserPrincipalLookupService getUserPrincipalLookupService() {
        return base.getUserPrincipalLookupService();
    }

    @Override
    public WatchService newWatchService() {
        throw new UnsupportedOperationException();
    }
}
