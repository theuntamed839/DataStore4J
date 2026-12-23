package io.github.theuntamed839.datastore4j.db;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExpandingByteBufferTest {

    @Test
    void ensureRemainingGrowsBeyondInitialCapacity() {
        var buffer = new ExpandingByteBuffer();
        buffer.ensureRemaining(10_000);
        assertTrue(buffer.remaining() >= 10_000);
        buffer.limit(10_000); // threw "newLimit > capacity" before D-31 was fixed
        assertEquals(10_000, buffer.remaining());
    }

    @Test
    void ensureRemainingKeepsBytesAlreadyWritten() {
        var buffer = new ExpandingByteBuffer();
        buffer.put(new byte[]{1, 2, 3});
        buffer.ensureRemaining(5_000);
        buffer.flip();
        byte[] read = new byte[3];
        buffer.get(read);
        assertArrayEquals(new byte[]{1, 2, 3}, read);
    }

    @Test
    void ensureRemainingIsANoOpWhenThereIsRoom() {
        var buffer = new ExpandingByteBuffer();
        var before = buffer.getBuffer();
        buffer.ensureRemaining(16);
        assertTrue(before == buffer.getBuffer(), "no reallocation when it already fits");
    }
}
