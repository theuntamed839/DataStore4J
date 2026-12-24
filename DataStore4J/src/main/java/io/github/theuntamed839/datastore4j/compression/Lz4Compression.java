package io.github.theuntamed839.datastore4j.compression;

import io.github.theuntamed839.datastore4j.constants.DBConstant.LZ4_IMPLEMENTATION;
import net.jpountz.lz4.*;

import java.util.Objects;

/**
 * LZ4 with a length prefix ({@code LZ4CompressorWithLength}). The block format is the same for every lz4-java
 * implementation, so data written with one is read by the other.
 */
public class Lz4Compression implements DataCompressionStrategy {
    private final LZ4_IMPLEMENTATION implementation;
    private final LZ4CompressorWithLength lz4CompressorWithLength;
    private final LZ4DecompressorWithLength lz4DecompressorWithLength;

    public Lz4Compression(LZ4_IMPLEMENTATION implementation) {
        this.implementation = Objects.requireNonNull(implementation, "LZ4 implementation can't be null");
        LZ4Factory lz4Factory = factoryFor(implementation);
        this.lz4CompressorWithLength = new LZ4CompressorWithLength(lz4Factory.fastCompressor());
        this.lz4DecompressorWithLength = new LZ4DecompressorWithLength(lz4Factory.fastDecompressor());
    }

    /**
     * D-14: PURE_JAVA is {@code safeInstance()}, not the Unsafe-based {@code fastestJavaInstance()}: bounds-checked,
     * and the Unsafe and native decompressors were the ones affected by CVE-2025-12183.
     */
    static LZ4Factory factoryFor(LZ4_IMPLEMENTATION implementation) {
        return switch (implementation) {
            case PURE_JAVA -> LZ4Factory.safeInstance();
            case JNI -> {
                try {
                    yield LZ4Factory.nativeInstance();
                } catch (Throwable e) { // AssertionError / UnsatisfiedLinkError when no native library fits
                    throw new IllegalStateException(
                            "LZ4 JNI implementation is not available on this platform; use PURE_JAVA", e);
                }
            }
        };
    }

    public LZ4_IMPLEMENTATION getImplementation() {
        return implementation;
    }

    @Override
    public byte[] compress(byte[] arr) {
        return lz4CompressorWithLength.compress(arr);
    }

    @Override
    public byte[] decompress(byte[] arr) {
        return lz4DecompressorWithLength.decompress(arr);
    }
}
