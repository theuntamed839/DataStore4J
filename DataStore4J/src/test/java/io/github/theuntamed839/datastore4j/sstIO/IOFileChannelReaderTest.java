package io.github.theuntamed839.datastore4j.sstIO;

import com.google.common.jimfs.Configuration;
import com.google.common.jimfs.Jimfs;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.ReadableByteChannel;
import java.nio.channels.WritableByteChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

public class IOFileChannelReaderTest extends AbstractIOReaderTest{

    @Override
    protected IOReader createReader(Path path) throws IOException {
        return new IOFileChannelReader(path);
    }

    @Override
    protected boolean requiresNativeDiskAccess() {
        return false;
    }

    // D-31: reads larger than the reader's initial 1 KB buffer used to throw "newLimit > capacity".

    /** Review of #9: large reads must not grow the per-thread direct buffer (it never shrinks). */
    @Test
    void largeReadsDoNotGrowTheThreadLocalBuffer() throws IOException {
        byte[] data = randomBytes(1 << 20);
        try (var fs = Jimfs.newFileSystem(Configuration.unix())) {
            Path file = Files.write(fs.getPath("/large.bin"), data);
            try (var reader = new IOFileChannelReader(file)) {
                reader.getInt();
                int capacityBefore = reader.threadBufferCapacity();
                reader.position(0);
                byte[] read = new byte[data.length];
                assertEquals(data.length, reader.read(read));
                assertArrayEquals(data, read);
                assertEquals(capacityBefore, reader.threadBufferCapacity());
            }
        }
    }

    /**
     * Review of #9: FileChannel.read may return fewer bytes than asked for. JIMFS never does, so this uses a
     * channel that returns one byte per call, for both large reads and the primitive getters.
     */
    @Test
    void shortReadsFromTheChannelAreRetriedUntilFull() throws IOException {
        byte[] large = randomBytes(5_000);
        var bytes = ByteBuffer.allocate(Long.BYTES + Integer.BYTES + large.length + 1);
        bytes.putLong(0x0102030405060708L).putInt(0x0A0B0C0D).put(large).put((byte) 0x7F);
        try (var fs = Jimfs.newFileSystem(Configuration.unix())) {
            Path file = Files.write(fs.getPath("/short.bin"), bytes.array());
            try (var reader = new IOFileChannelReader(new OneByteAtATimeChannel(FileChannel.open(file)))) {
                assertEquals(0x0102030405060708L, reader.getLong());
                assertEquals(0x0A0B0C0D, reader.getInt());
                byte[] read = new byte[large.length];
                assertEquals(large.length, reader.read(read));
                assertArrayEquals(large, read);
                assertEquals((byte) 0x7F, reader.get());
                assertEquals(-1, reader.read());
            }
        }
    }

    /**
     * Review of #15: a heap-array read goes through a JDK per-thread temporary direct buffer as big as the request,
     * so a single huge FileChannel.read would leave a huge cached buffer. Reads must be at most MAX_READ_CHUNK.
     */
    @Test
    void largeReadsReachTheChannelInBoundedChunks() throws IOException {
        byte[] data = randomBytes(IOFileChannelReader.MAX_READ_CHUNK * 3 + 123);
        try (var fs = Jimfs.newFileSystem(Configuration.unix())) {
            Path file = Files.write(fs.getPath("/chunks.bin"), data);
            var channel = new LargestRequestRecordingChannel(FileChannel.open(file));
            try (var reader = new IOFileChannelReader(channel)) {
                byte[] read = new byte[data.length];
                assertEquals(data.length, reader.read(read));
                assertArrayEquals(data, read);
            }
            assertEquals(IOFileChannelReader.MAX_READ_CHUNK, channel.largestRequest);
        }
    }

    /** Delegates to a real channel and records the largest read(ByteBuffer) request. */
    private static final class LargestRequestRecordingChannel extends OneByteAtATimeChannel {
        int largestRequest;

        LargestRequestRecordingChannel(FileChannel delegate) {
            super(delegate);
        }

        @Override
        public int read(ByteBuffer dst) throws IOException {
            largestRequest = Math.max(largestRequest, dst.remaining());
            return delegate.read(dst);
        }
    }

    /** Delegates to a real channel, but every read(ByteBuffer) returns at most one byte. */
    private static class OneByteAtATimeChannel extends FileChannel {
        protected final FileChannel delegate;

        OneByteAtATimeChannel(FileChannel delegate) {
            this.delegate = delegate;
        }

        @Override
        public int read(ByteBuffer dst) throws IOException {
            if (!dst.hasRemaining()) {
                return 0;
            }
            var one = ByteBuffer.allocate(1);
            int n = delegate.read(one);
            if (n > 0) {
                dst.put(one.flip());
            }
            return n;
        }

        @Override public long read(ByteBuffer[] dsts, int offset, int length) { throw new UnsupportedOperationException(); }
        @Override public int write(ByteBuffer src) { throw new UnsupportedOperationException(); }
        @Override public long write(ByteBuffer[] srcs, int offset, int length) { throw new UnsupportedOperationException(); }
        @Override public long position() throws IOException { return delegate.position(); }
        @Override public FileChannel position(long newPosition) throws IOException { delegate.position(newPosition); return this; }
        @Override public long size() throws IOException { return delegate.size(); }
        @Override public FileChannel truncate(long size) { throw new UnsupportedOperationException(); }
        @Override public void force(boolean metaData) { throw new UnsupportedOperationException(); }
        @Override public long transferTo(long position, long count, WritableByteChannel target) { throw new UnsupportedOperationException(); }
        @Override public long transferFrom(ReadableByteChannel src, long position, long count) { throw new UnsupportedOperationException(); }
        @Override public int read(ByteBuffer dst, long position) { throw new UnsupportedOperationException(); }
        @Override public int write(ByteBuffer src, long position) { throw new UnsupportedOperationException(); }
        @Override public MappedByteBuffer map(MapMode mode, long position, long size) { throw new UnsupportedOperationException(); }
        @Override public FileLock lock(long position, long size, boolean shared) { throw new UnsupportedOperationException(); }
        @Override public FileLock tryLock(long position, long size, boolean shared) { throw new UnsupportedOperationException(); }
        @Override protected void implCloseChannel() throws IOException { delegate.close(); }
    }

    @Test
    void readsMoreThanOneKilobyteInOneCall() throws IOException {
        byte[] data = randomBytes(5_000);
        try (var fs = Jimfs.newFileSystem(Configuration.unix())) {
            Path file = Files.write(fs.getPath("/large.bin"), data);
            try (var reader = new IOFileChannelReader(file)) {
                byte[] read = new byte[data.length];
                assertEquals(data.length, reader.read(read));
                assertArrayEquals(data, read);
                assertEquals(-1, reader.read(), "nothing left after reading the whole file");
            }
        }
    }

    @Test
    void largeReadKeepsPositionForFollowingSmallReads() throws IOException {
        byte[] large = randomBytes(3_000);
        long marker = 0x0102030405060708L;
        byte[] data = ByteBuffer.allocate(large.length + Long.BYTES).put(large).putLong(marker).array();
        try (var fs = Jimfs.newFileSystem(Configuration.unix())) {
            Path file = Files.write(fs.getPath("/mixed.bin"), data);
            try (var reader = new IOFileChannelReader(file)) {
                byte[] read = new byte[large.length];
                reader.get(read);
                assertArrayEquals(large, read);
                assertEquals(marker, reader.getLong(), "the long right after the large read");
                assertEquals(data.length, reader.position());
            }
        }
    }

    @Test
    void readingPastEndOfFileStillUnderflowsAfterTheFix() throws IOException {
        try (var fs = Jimfs.newFileSystem(Configuration.unix())) {
            Path file = Files.write(fs.getPath("/short.bin"), new byte[]{1, 2, 3});
            try (var reader = new IOFileChannelReader(file)) {
                assertThrows(BufferUnderflowException.class, reader::getLong, "same behaviour as the mmap reader");
            }
        }
    }

    private static byte[] randomBytes(int size) {
        byte[] bytes = new byte[size];
        new Random(31).nextBytes(bytes);
        return bytes;
    }
}
