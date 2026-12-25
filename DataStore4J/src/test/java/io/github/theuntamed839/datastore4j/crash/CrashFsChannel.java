package io.github.theuntamed839.datastore4j.crash;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.ReadableByteChannel;
import java.nio.channels.WritableByteChannel;
import java.nio.file.Path;
import java.util.Objects;

/** A JIMFS file channel whose writes and forces are counted, can be the crash point, and are tracked for power loss. */
final class CrashFsChannel extends FileChannel {
    private final CrashFs crashFs;
    private final FileChannel delegate;
    private volatile Path basePath;
    private volatile boolean unlinked;

    CrashFsChannel(CrashFs crashFs, FileChannel delegate, Path basePath) {
        this.crashFs = crashFs;
        this.delegate = delegate;
        this.basePath = basePath;
        crashFs.trackChannel(this);
    }

    Path currentPath() {
        return basePath;
    }

    void relocate(Path newBasePath) {
        this.basePath = newBasePath;
    }

    boolean isUnlinked() {
        return unlinked;
    }

    void markUnlinked() {
        this.unlinked = true;
    }

    @Override
    public int write(ByteBuffer src) throws IOException {
        return crashFs.runMutation("write " + basePath,
                () -> delegate.write(src),
                () -> {
                    if (crashFs.tornWrites() && src.remaining() > 1) {
                        int keep = crashFs.randomBelow(src.remaining());
                        if (keep > 0) {
                            ByteBuffer prefix = src.slice().limit(keep);
                            while (prefix.hasRemaining()) {
                                delegate.write(prefix);
                            }
                        }
                    }
                });
    }

    @Override
    public long write(ByteBuffer[] srcs, int offset, int length) throws IOException {
        return crashFs.runMutation("write " + basePath,
                () -> delegate.write(srcs, offset, length),
                () -> {
                    if (!crashFs.tornWrites()) {
                        return;
                    }
                    Objects.checkFromIndexSize(offset, length, srcs.length);
                    long total = 0;
                    for (int i = offset; i < offset + length; i++) {
                        total += srcs[i].remaining();
                    }
                    if (total <= 1) {
                        return;
                    }
                    long keep = crashFs.randomBelow(total > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) total);
                    for (int i = offset; i < offset + length && keep > 0; i++) {
                        ByteBuffer buf = srcs[i];
                        int rem = buf.remaining();
                        if (rem == 0) {
                            continue;
                        }
                        int toWrite = (int) Math.min(rem, keep);
                        ByteBuffer prefix = buf.slice().limit(toWrite);
                        while (prefix.hasRemaining()) {
                            delegate.write(prefix);
                        }
                        keep -= toWrite;
                    }
                });
    }

    @Override
    public int write(ByteBuffer src, long position) throws IOException {
        return crashFs.runMutation("write " + basePath,
                () -> delegate.write(src, position),
                () -> {
                    if (crashFs.tornWrites() && src.remaining() > 1) {
                        int keep = crashFs.randomBelow(src.remaining());
                        if (keep > 0) {
                            ByteBuffer prefix = src.slice().limit(keep);
                            long pos = position;
                            while (prefix.hasRemaining()) {
                                pos += delegate.write(prefix, pos);
                            }
                        }
                    }
                });
    }

    @Override
    public FileChannel truncate(long size) throws IOException {
        crashFs.runMutation("truncate " + basePath, () -> delegate.truncate(size));
        return this;
    }

    @Override
    public void force(boolean metaData) throws IOException {
        crashFs.runMutation("force " + basePath, () -> {
            delegate.force(metaData);
            crashFs.forced(this);
        });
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
        crashFs.untrackChannel(this);
        delegate.close(); // closing is allowed after a crash: it changes nothing on disk
    }
}
