package io.github.theuntamed839.datastore4j.compression;

import io.github.theuntamed839.datastore4j.constants.DBConstant;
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

    private final Lz4Compression lz4 = new Lz4Compression(DBConstant.LZ4_IMPLEMENTATION.PURE_JAVA);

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
    void bothImplementationsReadTheOldNativeGoldenBlocks() throws Exception {
        var jni = new Lz4Compression(DBConstant.LZ4_IMPLEMENTATION.JNI);
        List<String> lines;
        try (var in = Objects.requireNonNull(getClass().getResourceAsStream("/compression/lz4-java-1.8.0-native-golden.txt"));
             var reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            lines = reader.lines().toList();
        }
        for (int i = 0; i < lines.size(); i += 2) {
            byte[] original = Base64.getDecoder().decode(lines.get(i));
            byte[] writtenByOldCode = Base64.getDecoder().decode(lines.get(i + 1));
            assertArrayEquals(original, jni.decompress(writtenByOldCode), "JNI, fixture pair " + (i / 2));
        }
    }

    /** The implementation can change between runs of one database, so each must read what the other wrote. */
    @Test
    void eachImplementationReadsWhatTheOtherWrote() {
        var java = new Lz4Compression(DBConstant.LZ4_IMPLEMENTATION.PURE_JAVA);
        var jni = new Lz4Compression(DBConstant.LZ4_IMPLEMENTATION.JNI);
        var random = new Random(11);
        for (int size : new int[]{0, 1, 100, 4_096, 70_000, 1 << 20}) {
            byte[] randomBytes = new byte[size];
            random.nextBytes(randomBytes);
            byte[] text = "user-42,".repeat(size / 8 + 1).substring(0, size).getBytes(StandardCharsets.UTF_8);
            for (byte[] input : List.of(randomBytes, text)) {
                assertArrayEquals(input, java.decompress(jni.compress(input)), "JNI -> Java, size " + size);
                assertArrayEquals(input, jni.decompress(java.compress(input)), "Java -> JNI, size " + size);
            }
        }
    }

    @Test
    void reportsWhichImplementationItUses() {
        assertEquals(DBConstant.LZ4_IMPLEMENTATION.PURE_JAVA, lz4.getImplementation());
        assertEquals("LZ4Factory:JavaSafe", Lz4Compression.factoryFor(DBConstant.LZ4_IMPLEMENTATION.PURE_JAVA).toString());
        assertEquals("LZ4Factory:JNI", Lz4Compression.factoryFor(DBConstant.LZ4_IMPLEMENTATION.JNI).toString());
        assertThrows(NullPointerException.class, () -> new Lz4Compression(null));
    }

    /**
     * Guards the reason JNI exists: both directions must really be native. (In lz4-java 1.16.0 the JNI factory's
     * fastDecompressor() is pure Java, so an implementation using it would silently decompress in Java.)
     */
    @Test
    void jniReallyCompressesAndDecompressesNatively() {
        assertEquals("LZ4JNICompressor / LZ4JNISafeDecompressor",
                new Lz4Compression(DBConstant.LZ4_IMPLEMENTATION.JNI).implementationClasses());
        assertEquals("LZ4JavaSafeCompressor / LZ4JavaSafeSafeDecompressor",
                new Lz4Compression(DBConstant.LZ4_IMPLEMENTATION.PURE_JAVA).implementationClasses());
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
