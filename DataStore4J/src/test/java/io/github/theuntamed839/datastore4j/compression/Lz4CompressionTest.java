package io.github.theuntamed839.datastore4j.compression;

import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * D-14: LZ4 moved from lz4-java 1.8.0 {@code nativeInstance()} (JNI, and affected by CVE-2025-12183) to the maintained
 * fork's pure-Java {@code safeInstance()}.
 */
class Lz4CompressionTest {

    private final Lz4Compression lz4 = new Lz4Compression();

    /**
     * Existing databases were written by lz4-java 1.8.0's JNI compressor. The fixture holds (input, compressed) pairs
     * produced by exactly that code before the switch; the new implementation must read them back byte for byte.
     */
    @Test
    void readsBlocksWrittenByTheOldNativeImplementation() throws Exception {
        List<String> lines;
        try (var in = Objects.requireNonNull(getClass().getResourceAsStream("/compression/lz4-java-1.8.0-native-golden.txt"));
             var reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            lines = reader.lines().toList();
        }
        assertEquals(6, lines.size(), "3 (input, compressed) pairs");
        for (int i = 0; i < lines.size(); i += 2) {
            byte[] original = Base64.getDecoder().decode(lines.get(i));
            byte[] writtenByOldCode = Base64.getDecoder().decode(lines.get(i + 1));
            assertArrayEquals(original, lz4.decompress(writtenByOldCode), "fixture pair " + (i / 2));
        }
    }

    @Test
    void roundTripsCompressibleRandomEmptyAndLargeInputs() throws Exception {
        var random = new Random(7);
        byte[] randomBytes = new byte[10_000];
        random.nextBytes(randomBytes);
        byte[] large = new byte[1 << 20];
        random.nextBytes(large);
        byte[] compressible = "abc".repeat(5_000).getBytes(StandardCharsets.UTF_8);

        for (byte[] input : List.of(new byte[0], new byte[]{42}, compressible, randomBytes, large)) {
            assertArrayEquals(input, lz4.decompress(lz4.compress(input)), "length " + input.length);
        }
    }

    @Test
    void compressibleInputActuallyShrinks() throws Exception {
        byte[] compressible = "abc".repeat(5_000).getBytes(StandardCharsets.UTF_8);
        assertFalse(lz4.compress(compressible).length >= compressible.length);
    }

    /** The bounds-checked decompressor must reject corrupt input with an exception, never read out of bounds. */
    @Test
    void corruptInputFailsWithAnException() throws Exception {
        byte[] compressed = lz4.compress("abc".repeat(1_000).getBytes(StandardCharsets.UTF_8));
        byte[] truncated = java.util.Arrays.copyOf(compressed, compressed.length / 2);
        assertThrows(RuntimeException.class, () -> lz4.decompress(truncated));
    }
}
