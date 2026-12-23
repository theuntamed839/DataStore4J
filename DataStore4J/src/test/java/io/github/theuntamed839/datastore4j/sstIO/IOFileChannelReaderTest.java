package io.github.theuntamed839.datastore4j.sstIO;

import com.google.common.jimfs.Configuration;
import com.google.common.jimfs.Jimfs;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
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
