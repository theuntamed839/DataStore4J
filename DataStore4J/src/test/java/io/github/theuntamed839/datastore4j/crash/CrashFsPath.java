package io.github.theuntamed839.datastore4j.crash;

import java.io.IOException;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.ProviderMismatchException;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;

/** A path on {@link CrashFsFileSystem}: wraps a JIMFS path, so that file operations on it reach {@link CrashFsProvider}. */
final class CrashFsPath implements Path {
    private final CrashFsFileSystem fileSystem;
    final Path base;

    CrashFsPath(CrashFsFileSystem fileSystem, Path base) {
        this.fileSystem = fileSystem;
        this.base = base;
    }

    static Path unwrap(Path path) {
        if (path instanceof CrashFsPath crashPath) {
            return crashPath.base;
        }
        throw new ProviderMismatchException("Not a CrashFs path: " + path);
    }

    private Path wrap(Path basePath) {
        return basePath == null ? null : fileSystem.wrap(basePath);
    }

    @Override public FileSystem getFileSystem() { return fileSystem; }
    @Override public boolean isAbsolute() { return base.isAbsolute(); }
    @Override public Path getRoot() { return wrap(base.getRoot()); }
    @Override public Path getFileName() { return wrap(base.getFileName()); }
    @Override public Path getParent() { return wrap(base.getParent()); }
    @Override public int getNameCount() { return base.getNameCount(); }
    @Override public Path getName(int index) { return wrap(base.getName(index)); }
    @Override public Path subpath(int beginIndex, int endIndex) { return wrap(base.subpath(beginIndex, endIndex)); }
    @Override public boolean startsWith(Path other) { return other instanceof CrashFsPath p && base.startsWith(p.base); }
    @Override public boolean endsWith(Path other) { return other instanceof CrashFsPath p && base.endsWith(p.base); }
    @Override public Path normalize() { return wrap(base.normalize()); }
    @Override public Path resolve(Path other) { return wrap(base.resolve(unwrap(other))); }
    @Override public Path relativize(Path other) { return wrap(base.relativize(unwrap(other))); }
    @Override public URI toUri() { return base.toUri(); }
    @Override public Path toAbsolutePath() { return wrap(base.toAbsolutePath()); }
    @Override public Path toRealPath(LinkOption... options) throws IOException { return wrap(base.toRealPath(options)); }
    @Override public int compareTo(Path other) { return base.compareTo(unwrap(other)); }
    @Override public String toString() { return base.toString(); }

    @Override
    public WatchKey register(WatchService watcher, WatchEvent.Kind<?>[] events, WatchEvent.Modifier... modifiers) {
        throw new UnsupportedOperationException();
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof CrashFsPath other && other.fileSystem == fileSystem && other.base.equals(base);
    }

    @Override
    public int hashCode() {
        return base.hashCode();
    }
}
