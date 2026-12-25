package io.github.theuntamed839.datastore4j.crash;

import java.io.IOException;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.AccessMode;
import java.nio.file.CopyOption;
import java.nio.file.DirectoryStream;
import java.nio.file.FileStore;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.FileAttributeView;
import java.nio.file.spi.FileSystemProvider;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

/** Routes every operation on {@link CrashFsPath}s to JIMFS, counting mutations and checking for a crash first. */
final class CrashFsProvider extends FileSystemProvider {
    private final CrashFs crashFs;
    CrashFsFileSystem fileSystem;

    CrashFsProvider(CrashFs crashFs) {
        this.crashFs = crashFs;
    }

    private static Path base(Path path) {
        return CrashFsPath.unwrap(path);
    }

    private FileSystemProvider baseProvider() {
        return fileSystem.base.provider();
    }

    @Override
    public String getScheme() {
        return "crashfs";
    }

    @Override
    public FileSystem newFileSystem(URI uri, Map<String, ?> env) {
        throw new UnsupportedOperationException();
    }

    @Override
    public FileSystem getFileSystem(URI uri) {
        throw new UnsupportedOperationException();
    }

    @Override
    public Path getPath(URI uri) {
        throw new UnsupportedOperationException();
    }

    @Override
    public FileChannel newFileChannel(Path path, Set<? extends OpenOption> options, FileAttribute<?>... attrs)
            throws IOException {
        Path base = base(path);
        // Under the mutation lock, so the existence check, the open and channel tracking are one step for
        // concurrent moves, deletes and survivingFileSystem.
        return crashFs.underMutationLock(() -> openChannel(base, options, attrs));
    }

    private FileChannel openChannel(Path base, Set<? extends OpenOption> options, FileAttribute<?>... attrs)
            throws IOException {
        boolean writing = options.contains(StandardOpenOption.WRITE) || options.contains(StandardOpenOption.APPEND);
        boolean mayCreate = options.contains(StandardOpenOption.CREATE) || options.contains(StandardOpenOption.CREATE_NEW);
        boolean creates = mayCreate && !Files.exists(base);
        FileChannel channel;
        if (creates || options.contains(StandardOpenOption.TRUNCATE_EXISTING) && writing) {
            channel = crashFs.runMutation((creates ? "create " : "truncate ") + base, () -> {
                FileChannel ch = baseProvider().newFileChannel(base, options, attrs);
                if (creates) {
                    crashFs.created(base);
                }
                return ch;
            }, null);
        } else {
            crashFs.checkNotCrashed();
            channel = baseProvider().newFileChannel(base, options, attrs);
        }
        return new CrashFsChannel(crashFs, channel, base);
    }

    @Override
    public SeekableByteChannel newByteChannel(Path path, Set<? extends OpenOption> options, FileAttribute<?>... attrs)
            throws IOException {
        return newFileChannel(path, options, attrs);
    }

    @Override
    public DirectoryStream<Path> newDirectoryStream(Path dir, DirectoryStream.Filter<? super Path> filter)
            throws IOException {
        crashFs.checkNotCrashed();
        DirectoryStream<Path> stream = baseProvider().newDirectoryStream(base(dir),
                p -> filter.accept(fileSystem.wrap(p)));
        return new DirectoryStream<>() {
            @Override
            public Iterator<Path> iterator() {
                checkNotCrashedUnchecked();
                Iterator<Path> it = stream.iterator();
                return new Iterator<>() {
                    @Override
                    public boolean hasNext() {
                        checkNotCrashedUnchecked();
                        return it.hasNext();
                    }

                    @Override
                    public Path next() {
                        checkNotCrashedUnchecked();
                        return fileSystem.wrap(it.next());
                    }
                };
            }

            @Override
            public void close() throws IOException {
                stream.close();
            }
        };
    }

    @Override
    public void createDirectory(Path dir, FileAttribute<?>... attrs) throws IOException {
        Path base = base(dir);
        crashFs.runMutation("mkdir " + base, () -> baseProvider().createDirectory(base, attrs));
    }

    @Override
    public void delete(Path path) throws IOException {
        Path base = base(path);
        crashFs.deleteFile(base, () -> baseProvider().delete(base));
    }

    @Override
    public void copy(Path source, Path target, CopyOption... options) throws IOException {
        Path baseSource = base(source);
        Path baseTarget = base(target);
        crashFs.runMutation("copy " + baseSource + " -> " + baseTarget, () -> {
            baseProvider().copy(baseSource, baseTarget, options);
            crashFs.created(baseTarget);
        });
    }

    @Override
    public void move(Path source, Path target, CopyOption... options) throws IOException {
        Path baseSource = base(source);
        Path baseTarget = base(target);
        crashFs.moveFile(baseSource, baseTarget, () -> baseProvider().move(baseSource, baseTarget, options));
    }

    @Override
    public boolean isSameFile(Path path, Path path2) throws IOException {
        crashFs.checkNotCrashed();
        return baseProvider().isSameFile(base(path), base(path2));
    }

    @Override
    public boolean isHidden(Path path) throws IOException {
        crashFs.checkNotCrashed();
        return baseProvider().isHidden(base(path));
    }

    @Override
    public FileStore getFileStore(Path path) throws IOException {
        crashFs.checkNotCrashed();
        return baseProvider().getFileStore(base(path));
    }

    @Override
    public void checkAccess(Path path, AccessMode... modes) throws IOException {
        crashFs.checkNotCrashed();
        baseProvider().checkAccess(base(path), modes);
    }

    @Override
    public <V extends FileAttributeView> V getFileAttributeView(Path path, Class<V> type, LinkOption... options) {
        checkNotCrashedUnchecked();
        return baseProvider().getFileAttributeView(base(path), type, options);
    }

    @Override
    public <A extends BasicFileAttributes> A readAttributes(Path path, Class<A> type, LinkOption... options)
            throws IOException {
        crashFs.checkNotCrashed();
        return baseProvider().readAttributes(base(path), type, options);
    }

    @Override
    public Map<String, Object> readAttributes(Path path, String attributes, LinkOption... options) throws IOException {
        crashFs.checkNotCrashed();
        return baseProvider().readAttributes(base(path), attributes, options);
    }

    @Override
    public void setAttribute(Path path, String attribute, Object value, LinkOption... options) throws IOException {
        Path base = base(path);
        crashFs.runMutation("setattr " + base, () -> baseProvider().setAttribute(base, attribute, value, options));
    }

    private void checkNotCrashedUnchecked() {
        try {
            crashFs.checkNotCrashed();
        } catch (SimulatedCrashException e) {
            throw sneakyThrow(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> RuntimeException sneakyThrow(Throwable t) throws T {
        throw (T) t;
    }
}
