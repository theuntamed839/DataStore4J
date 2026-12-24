package io.github.theuntamed839.datastore4j.compression;

import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Objects;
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

    /** Existing databases were written by snappy-java 1.1.8.4. The fixture holds (input, compressed) pairs it made. */
    @Test
    void readsBlocksWrittenBySnappyJava_1_1_8_4() throws Exception {
        var snappy = new SnappyCompression();
        List<String> lines;
        try (var in = Objects.requireNonNull(getClass().getResourceAsStream("/compression/snappy-java-1.1.8.4-golden.txt"));
             var reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            lines = reader.lines().toList();
        }
        assertEquals(6, lines.size(), "3 (input, compressed) pairs");
        for (int i = 0; i < lines.size(); i += 2) {
            byte[] original = Base64.getDecoder().decode(lines.get(i));
            assertArrayEquals(original, snappy.decompress(Base64.getDecoder().decode(lines.get(i + 1))), "pair " + (i / 2));
        }
    }

    @Test
    void missingSnappyJavaFailsFastWithAClearMessage() {
        var error = assertThrows(IllegalStateException.class,
                () -> SnappyCompression.requireAvailable("org.xerial.snappy.DoesNotExist"));
        assertEquals(SnappyCompression.MISSING_MESSAGE, error.getMessage());
    }
}
