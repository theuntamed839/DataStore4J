package io.github.theuntamed839.datastore4j.compression;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** D-14: snappy-java is optional now, and was upgraded from 1.1.8.4 (several CVEs) to 1.1.10.13. */
class SnappyCompressionTest {

    @Test
    void roundTripsWhenSnappyJavaIsPresent() throws Exception {
        var snappy = new SnappyCompression();
        byte[] random = new byte[10_000];
        new Random(3).nextBytes(random);
        byte[] text = "snappy ".repeat(2_000).getBytes(StandardCharsets.UTF_8);
        for (byte[] input : List.of(new byte[0], new byte[]{1}, random, text)) {
            assertArrayEquals(input, snappy.decompress(snappy.compress(input)), "length " + input.length);
        }
    }

    @Test
    void missingSnappyJavaFailsFastWithAClearMessage() {
        var error = assertThrows(IllegalStateException.class,
                () -> SnappyCompression.requireAvailable("org.xerial.snappy.DoesNotExist"));
        assertEquals(SnappyCompression.MISSING_MESSAGE, error.getMessage());
    }
}
