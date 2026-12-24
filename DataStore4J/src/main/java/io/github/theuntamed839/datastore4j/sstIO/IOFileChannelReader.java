package io.github.theuntamed839.datastore4j.sstIO;

import io.github.theuntamed839.datastore4j.db.ExpandingByteBuffer;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * TODO:
 * 1. Page Size reading in buffer.
 */
public class IOFileChannelReader extends IOReader {
    /**
     * Largest single FileChannel.read into a caller's array. For a heap buffer the JDK reads through a temporary
     * direct buffer of the same size and keeps it cached per thread (unbounded unless -Djdk.nio.maxCachedBufferSize
     * is set), so chunking keeps that cache at 64 KB instead of the largest value ever read.
     */
    static final int MAX_READ_CHUNK = 64 * 1024;

    private java.nio.channels.FileChannel channel;
    private final ThreadLocal<ExpandingByteBuffer> bufferThreadLocal = ThreadLocal.withInitial(ExpandingByteBuffer::new);

    public IOFileChannelReader(Path path) throws IOException {
        this(FileChannel.open(path, StandardOpenOption.READ));
    }

    /** Package-private: lets tests supply a channel, for example one that returns fewer bytes than asked for. */
    IOFileChannelReader(FileChannel channel) {
        this.channel = channel;
    }

    @Override
    public int read() throws IOException {
        return hasRemaining() ? (extractValue(Byte.BYTES).get() & 0xFF) : -1;
    }

    @Override
    public int read(byte[] item) throws IOException {
        return read(item, 0, item.length);
    }

    @Override
    public int read(byte[] item, int offset, int length) throws IOException {
        if (!hasRemaining()) {
            return -1;
        }
        if (item == null) {
            throw new NullPointerException();
        }
        if (offset < 0 || length < 0 || offset + length > item.length) {
            throw new IndexOutOfBoundsException();
        }

        int numberOfBytesCouldBeRead = (int) Math.min(length, remaining());
        // Straight into the caller's array, not via the thread-local buffer: that buffer would otherwise grow to the
        // largest value ever read, per thread and per reader, and never shrink. In chunks, so the JDK's own per-thread
        // temporary direct buffer (see MAX_READ_CHUNK) stays bounded too.
        var target = ByteBuffer.wrap(item, offset, numberOfBytesCouldBeRead);
        int end = target.limit();
        while (target.position() < end) {
            target.limit(Math.min(end, target.position() + MAX_READ_CHUNK));
            int before = target.position();
            readFully(target);
            if (target.position() - before == 0) {
                break; // end of file
            }
        }
        return target.position() - offset;
    }

    @Override
    public long getLong() throws IOException {
        return extractValue(Long.BYTES).getLong();
    }

    @Override
    public int getInt() throws IOException {
        return extractValue(Integer.BYTES).getInt();
    }

    @Override
    public long position() throws IOException {
        return channel.position();
    }

    @Override
    public void position(long positionToMove) throws IOException {
        channel.position(positionToMove);
    }

    @Override
    public boolean hasRemaining() throws IOException {
        return channel.isOpen() && channel.position() < channel.size();
    }

    private long remaining() throws IOException {
        return channel.size() - channel.position();
    }

    @Override
    public byte get() throws IOException {
        return extractValue(Byte.BYTES).get();
    }

    @Override
    public void get(byte[] item) throws IOException {
        read(item, 0, item.length);
    }

    /**
     * Reads the next {@code length} bytes (at most a long's 8, for the primitive getters) into the thread-local
     * buffer, ready to be consumed. At the end of the file the buffer holds fewer bytes, and consuming past them
     * throws {@link java.nio.BufferUnderflowException}, the same as the mmap reader.
     */
    private ExpandingByteBuffer extractValue(int length) throws IOException {
        var buffer = bufferThreadLocal.get();
        buffer.clear();
        buffer.limit(length);
        readFully(buffer.getBuffer());
        buffer.flip();
        return buffer;
    }

    /** {@link FileChannel#read} may return fewer bytes than asked for: loop until full or the end of the file. */
    private void readFully(ByteBuffer target) throws IOException {
        while (target.hasRemaining()) {
            if (channel.read(target) < 0) {
                break; // end of file
            }
        }
    }

    /** For tests: the calling thread's buffer capacity, to check that large reads don't grow it. */
    int threadBufferCapacity() {
        return bufferThreadLocal.get().getBuffer().capacity();
    }

    @Override
    public void close() throws IOException {
        channel.close();
        channel = null;
    }
}
