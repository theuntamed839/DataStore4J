package io.github.theuntamed839.datastore4j.crash;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.ReadableByteChannel;
import java.nio.channels.WritableByteChannel;
import java.nio.file.Path;

/** A JIMFS file channel whose writes and forces are counted, can be the crash point, and are tracked for power loss. */
final class CrashFsChannel extends FileChannel {
    private final CrashFs crashFs;
    private final FileChannel delegate;
    private final Path basePath;

    CrashFsChannel(CrashFs crashFs, FileChannel delegate, Path basePath) {
        this.crashFs = crashFs;
        this.delegate = delegate;
        this.basePath = basePath;
    }

    @Override
    public int write(ByteBuffer src) throws IOException {
        if (crashFs.countMutation("write " + basePath)) {
            if (crashFs.tornWrites() && src.remaining() > 1) {
                ByteBuffer prefix = src.slice().limit(crashFs.randomBelow(src.remaining()));
                delegate.write(prefix);
            }
            throw new SimulatedCrashException();
        }
        return delegate.write(src);
    }

    @Override
    public long write(ByteBuffer[] srcs, int offset, int length) throws IOException {
        crashFs.mutation("write " + basePath);
        return delegate.write(srcs, offset, length);
    }

    @Override
    public int write(ByteBuffer src, long position) throws IOException {
        crashFs.mutation("write " + basePath);
        return delegate.write(src, position);
    }

    @Override
    public FileChannel truncate(long size) throws IOException {
        crashFs.mutation("truncate " + basePath);
        delegate.truncate(size);
        return this;
    }

    @Override
    public void force(boolean metaData) throws IOException {
        crashFs.mutation("force " + basePath);
        delegate.force(metaData);
        crashFs.forced(basePath);
    }

    @Override
    public int read(ByteBuffer dst) throws IOException {
        crashFs.checkNotCrashed();
        return delegate.read(dst);
    }

    @Override
    public long read(ByteBuffer[] dsts, int offset, int length) throws IOException {
        crashFs.checkNotCrashed();
        return delegate.read(dsts, offset, length);
    }

    @Override
    public int read(ByteBuffer dst, long position) throws IOException {
        crashFs.checkNotCrashed();
        return delegate.read(dst, position);
    }

    @Override
    public long position() throws IOException {
        crashFs.checkNotCrashed();
        return delegate.position();
    }

    @Override
    public FileChannel position(long newPosition) throws IOException {
        crashFs.checkNotCrashed();
        delegate.position(newPosition);
        return this;
    }

    @Override
    public long size() throws IOException {
        crashFs.checkNotCrashed();
        return delegate.size();
    }

    @Override
    public long transferTo(long position, long count, WritableByteChannel target) {
        throw new UnsupportedOperationException();
    }

    @Override
    public long transferFrom(ReadableByteChannel src, long position, long count) {
        throw new UnsupportedOperationException();
    }

    @Override
    public MappedByteBuffer map(MapMode mode, long position, long size) {
        throw new UnsupportedOperationException("CrashFs doesn't support mmap; use DbOptions.disallowUseOfMMap()");
    }

    @Override
    public FileLock lock(long position, long size, boolean shared) throws IOException {
        crashFs.checkNotCrashed();
        return delegate.lock(position, size, shared);
    }

    @Override
    public FileLock tryLock(long position, long size, boolean shared) throws IOException {
        crashFs.checkNotCrashed();
        return delegate.tryLock(position, size, shared);
    }

    @Override
    protected void implCloseChannel() throws IOException {
        delegate.close(); // closing is allowed after a crash: it changes nothing on disk
    }
}
